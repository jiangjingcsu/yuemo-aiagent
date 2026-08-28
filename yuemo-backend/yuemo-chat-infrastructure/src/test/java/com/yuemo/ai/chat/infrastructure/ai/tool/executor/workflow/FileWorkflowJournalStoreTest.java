package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;

/**
 * {@link FileWorkflowJournalStore} JSONL 存储单元测试。
 * <p>
 * 覆盖 append 追加、read 按 seq 重排（并行完成顺序 ≠ 调用顺序）、truncate 清理、 损坏行容错与三态结果（含 Ok 的 object
 * 输出）的序列化往返。
 * </p>
 */
@DisplayName("文件型 journal 存储")
class FileWorkflowJournalStoreTest {

	@TempDir
	Path tempDir;

	private FileWorkflowJournalStore newStore() {
		return new FileWorkflowJournalStore(tempDir);
	}

	@Test
	void append后read按seq重排() {
		FileWorkflowJournalStore store = newStore();
		// 模拟并行完成：seq=2 先落盘，seq=1 后落盘（完成顺序反转）
		store.append("run-1", new com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry("key-2", 2,
				new AgentRunResult.Ok("two", 2)));
		store.append("run-1", new com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry("key-1", 1,
				new AgentRunResult.Ok("one", 1)));

		List<com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry> entries = store.read("run-1");

		assertThat(entries).hasSize(2);
		assertThat(entries.get(0).seq()).isEqualTo(1);
		assertThat(entries.get(0).key()).isEqualTo("key-1");
		assertThat(entries.get(1).seq()).isEqualTo(2);
	}

	@Test
	void 物体输出可序列化往返() {
		FileWorkflowJournalStore store = newStore();
		Map<String, Object> output = Map.of("topic", "AI", "count", 3);
		store.append("run-1", new com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry("k", 1,
				new AgentRunResult.Ok(output, 5)));

		List<com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry> entries = store.read("run-1");

		assertThat(entries).hasSize(1);
		AgentRunResult.Ok ok = (AgentRunResult.Ok) entries.get(0).result();
		assertThat(ok.output()).isEqualTo(output);
		assertThat(ok.outputTokens()).isEqualTo(5);
	}

	@Test
	void 三态结果往返() {
		FileWorkflowJournalStore store = newStore();
		store.append("run-1", new com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry("ok", 1,
				new AgentRunResult.Ok("text", 0)));
		store.append("run-1", new com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry("skipped", 2,
				new AgentRunResult.Skipped()));
		store.append("run-1", new com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry("dead", 3,
				new AgentRunResult.Dead(AgentRunResult.DeadReason.NO_STRUCTURED_OUTPUT, "preview")));

		List<com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry> entries = store.read("run-1");

		assertThat(entries).hasSize(3);
		assertThat(entries.get(0).result()).isInstanceOf(AgentRunResult.Ok.class);
		assertThat(entries.get(1).result()).isInstanceOf(AgentRunResult.Skipped.class);
		assertThat(((AgentRunResult.Dead) entries.get(2).result()).reason())
			.isEqualTo(AgentRunResult.DeadReason.NO_STRUCTURED_OUTPUT);
	}

	@Test
	void 不存在的run返回空列表() {
		FileWorkflowJournalStore store = newStore();

		assertThat(store.read("no-such-run")).isEmpty();
	}

	@Test
	void 损坏行跳过不影响其余() throws Exception {
		FileWorkflowJournalStore store = newStore();
		store.append("run-1", new com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry("a", 1,
				new AgentRunResult.Ok("one", 0)));
		// 手动注入损坏行
		Path file = tempDir.resolve("run-1").resolve("journal.jsonl");
		Files.writeString(file, "\n{not-json}\n", java.nio.charset.StandardCharsets.UTF_8,
				java.nio.file.StandardOpenOption.APPEND);

		List<com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry> entries = store.read("run-1");

		assertThat(entries).hasSize(1);
		assertThat(entries.get(0).key()).isEqualTo("a");
	}

	@Test
	void truncate清理整个run目录() {
		FileWorkflowJournalStore store = newStore();
		store.append("run-1", new com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry("a", 1,
				new AgentRunResult.Ok("one", 0)));

		store.truncate("run-1");

		assertThat(store.read("run-1")).isEmpty();
		assertThat(Files.exists(tempDir.resolve("run-1"))).isFalse();
	}

}