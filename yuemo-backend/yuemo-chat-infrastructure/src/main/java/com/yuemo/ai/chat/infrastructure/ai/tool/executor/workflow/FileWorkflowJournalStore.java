package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowJournalPort;

import tools.jackson.databind.ObjectMapper;

/**
 * 文件型 Journal 存储（JSONL，每个 run 一个文件），对齐 Claude Code 的 journal.ts。
 * <ul>
 * <li>路径：{@code <runsDir>/<runId>/journal.jsonl}</li>
 * <li>append 按完成顺序追加；read 按 {@code seq} 升序重排——并行完成顺序 ≠ 调用顺序， 读取侧排序保证 resume 时 key
 * 索引与调用顺序对齐且稳定</li>
 * <li>文件写用 {@link ReentrantLock} 串行化（虚拟线程池上禁止 synchronized）</li>
 * <li>JSON 序列化：经 Jackson 3（tools.jackson.databind），JournalEntry 携带 {@code @JsonTypeInfo}
 * 注解按 kind 判别子类型</li>
 * </ul>
 */
public final class FileWorkflowJournalStore implements WorkflowJournalPort {

	private static final Logger log = LoggerFactory.getLogger(FileWorkflowJournalStore.class);

	/** 日志文件名（对齐 Claude Code journal.jsonl）。 */
	private static final String JOURNAL_FILE = "journal.jsonl";

	private final Path runsDir;

	private final ReentrantLock lock = new ReentrantLock();

	private final tools.jackson.databind.ObjectMapper mapper;

	public FileWorkflowJournalStore(Path runsDir) {
		this(runsDir, tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build());
	}

	public FileWorkflowJournalStore(Path runsDir, ObjectMapper mapper) {
		this.runsDir = runsDir;
		this.mapper = mapper;
	}

	@Override
	public List<JournalEntry> read(String runId) {
		Path file = pathOf(runId);
		lock.lock();
		try {
			if (!Files.exists(file)) {
				return List.of();
			}
			String raw = Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
			List<JournalEntry> entries = new ArrayList<>();
			for (String line : raw.split("\n")) {
				if (line == null || line.isBlank()) {
					continue;
				}
				try {
					entries.add(mapper.readValue(line, JournalEntry.class));
				}
				catch (Exception e) {
					// 单行损坏跳过，不阻断整体回放
					log.warn("[WORKFLOW] journal 行损坏跳过 (runId={}): {}", runId, e.getMessage());
				}
			}
			// 并行完成顺序 ≠ 调用顺序；按 seq 重排使 resume 的 key 索引稳定
			return entries.stream().sorted(Comparator.comparingLong(JournalEntry::seq)).toList();
		}
		catch (IOException e) {
			log.warn("[WORKFLOW] journal 读取失败 (runId={}): {}", runId, e.getMessage());
			return List.of();
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public void append(String runId, JournalEntry entry) {
		lock.lock();
		try {
			Path file = pathOf(runId);
			Files.createDirectories(file.getParent());
			String line = mapper.writeValueAsString(entry);
			Files.writeString(file, line + "\n", java.nio.charset.StandardCharsets.UTF_8,
					java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		}
		catch (Exception e) {
			// journal 写失败不阻断 workflow（回放可用性降级为无）
			log.warn("[WORKFLOW] journal 追加失败 (runId={}): {}", runId, e.getMessage());
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public void truncate(String runId) {
		lock.lock();
		try {
			Path dir = pathOf(runId).getParent();
			if (dir != null && Files.exists(dir)) {
				// 仅删除该 run 的目录（含 journal.jsonl 与持久化脚本）
				try {
					Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
						try {
							Files.deleteIfExists(p);
						}
						catch (IOException e) {
							log.warn("[WORKFLOW] journal 清理失败 ({}): {}", p, e.getMessage());
						}
					});
				}
				catch (IOException e) {
					log.warn("[WORKFLOW] journal 目录遍历失败 ({}): {}", dir, e.getMessage());
				}
			}
		}
		finally {
			lock.unlock();
		}
	}

	private Path pathOf(String runId) {
		return runsDir.resolve(runId).resolve(JOURNAL_FILE);
	}

}