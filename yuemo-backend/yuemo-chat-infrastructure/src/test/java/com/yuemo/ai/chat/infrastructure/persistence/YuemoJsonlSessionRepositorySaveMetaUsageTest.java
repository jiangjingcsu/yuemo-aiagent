package com.yuemo.ai.chat.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;

import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.usage.UsageSnapshot;
import com.yuemo.ai.chat.domain.model.session.usage.UsageTotals;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.mapper.SessionMetaMapper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link YuemoJsonlSessionRepository#saveMeta(Session)} 无 usage 重载的 usage 基线保留验证。
 * <p>
 * 背景：该重载原先以 usage=null 原子重写整个 meta.json，把唯一持久化在 usage 节点的账本基线抹成 null。
 * switchModel/switchToolMode/archive/plan 切换/标题生成/动态工具装载等全部经此重载，turn 间或 turn 中调用后
 * 若进程崩溃，累计账本永久丢失（下个 turn 从零开始）。修复后语义为「本次变更不涉及 usage」——先读文件上既有 usage 快照随本次元数据一并写回。本测试验证：
 * </p>
 * <ul>
 * <li>既有基线 + 无 usage 重载保存 → 基线保留，元数据变更生效</li>
 * <li>新会话（无 usage 节点）经无 usage 重载保存 → 不凭空造出 usage</li>
 * <li>两参重载显式传快照 → 仍按传入值覆盖（turn 收尾路径不受影响）</li>
 * </ul>
 */
@DisplayName("YuemoJsonlSessionRepository.saveMeta 无 usage 重载保留 usage 基线")
class YuemoJsonlSessionRepositorySaveMetaUsageTest {

	private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

	@TempDir
	Path tempDir;

	@BeforeEach
	void setUp() {
		// 重定向基础目录到临时目录，避免污染真实 ~/.yuemoagent
		WorkspaceLayout.resetBaseDirForTest(tempDir);
	}

	/** 组装真实仓储链（workspace 仓储 + 路径缓存 + session 仓储），走文件系统真实读写 */
	private YuemoJsonlSessionRepository newRepository() {
		YuemoJsonlWorkspaceRepository workspaceRepository = new YuemoJsonlWorkspaceRepository(OBJECT_MAPPER,
				mock(ApplicationEventPublisher.class));
		return new YuemoJsonlSessionRepository(new SessionMetaMapper(OBJECT_MAPPER), workspaceRepository,
				new SessionPathCache(workspaceRepository, OBJECT_MAPPER));
	}

	private Session newSession(YuemoJsonlSessionRepository repository, Path cwd) {
		Workspace workspace = new YuemoJsonlWorkspaceRepository(OBJECT_MAPPER, mock(ApplicationEventPublisher.class))
			.findOrCreateByCwd(cwd, Workspace.create("项目A", cwd))
			.workspace();
		return Session.create(workspace, "coder", ModelSelector.of("anthropic", "claude-x"));
	}

	private UsageSnapshot snapshot(Session session, long input, long output) {
		return new UsageSnapshot(session.id(), new UsageTotals(input, output, 0, 0, 0, null), Map.of());
	}

	@Test
	@DisplayName("既有基线经无 usage 重载保存后保留（switchModel 等元数据变更路径）")
	void should_preserve_usage_baseline_on_single_arg_saveMeta() {
		YuemoJsonlSessionRepository repository = newRepository();
		Session session = newSession(repository, tempDir.resolve("projA"));
		// 建立 usage 基线（模拟上个 turn 收尾的持久化）
		repository.saveMeta(session, snapshot(session, 100, 50));

		// 模拟 switchModel 路径：改元数据后经无 usage 重载落盘
		session.switchModel(ModelSelector.of("openai", "gpt-5"));
		repository.saveMeta(session);

		assertThat(repository.loadUsageSnapshot(session.id())).hasValueSatisfying(usage -> {
			assertThat(usage.sessionTotals().input()).isEqualTo(100);
			assertThat(usage.sessionTotals().output()).isEqualTo(50);
		});
		// 元数据变更本身仍然生效
		assertThat(repository.loadMeta(session.id()))
			.hasValueSatisfying(s -> assertThat(s.model().model()).isEqualTo("gpt-5"));
	}

	@Test
	@DisplayName("新会话无 usage 节点时，无 usage 重载不凭空造出 usage")
	void should_not_fabricate_usage_for_new_session() {
		YuemoJsonlSessionRepository repository = newRepository();
		Session session = newSession(repository, tempDir.resolve("projB"));

		// 模拟 createSession 路径：meta 文件尚不存在，直接无 usage 重载保存
		repository.saveMeta(session);

		assertThat(repository.loadUsageSnapshot(session.id())).isEmpty();
	}

	@Test
	@DisplayName("两参重载显式传快照时按传入值覆盖（turn 收尾路径不受影响）")
	void should_overwrite_usage_when_explicit_snapshot_passed() {
		YuemoJsonlSessionRepository repository = newRepository();
		Session session = newSession(repository, tempDir.resolve("projC"));
		repository.saveMeta(session, snapshot(session, 100, 50));

		// 模拟 turn 收尾：新快照覆盖旧基线
		repository.saveMeta(session, snapshot(session, 300, 150));

		assertThat(repository.loadUsageSnapshot(session.id())).hasValueSatisfying(usage -> {
			assertThat(usage.sessionTotals().input()).isEqualTo(300);
			assertThat(usage.sessionTotals().output()).isEqualTo(150);
		});
	}

}
