package com.yuemo.ai.chat.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;

import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository.WorkspaceUpsert;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link YuemoJsonlWorkspaceRepository#findOrCreateByCwd} 并发窗口修复验证。
 * <p>
 * 背景：应用层原先「先 findByCwd 再 save」存在 check-and-save 并发窗口，同一 cwd 可被重复注册（曾导致 workspaces.json
 * 出现两条同名 verify-ref 记录）。修复后查重 + 保存收敛到仓储锁内一次完成，本测试验证：
 * </p>
 * <ul>
 * <li>cwd 不存在 → 新建（created=true）并落盘</li>
 * <li>cwd 已存在（含跨仓储实例缓存重载）→ 复用（created=false）且不产生重复条目</li>
 * <li>cwd 按绝对路径规范化比较，含冗余段（./../）的等价路径也能命中同一工作区</li>
 * </ul>
 */
@DisplayName("YuemoJsonlWorkspaceRepository.findOrCreateByCwd")
class YuemoJsonlWorkspaceRepositoryTest {

	private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

	@TempDir
	Path tempDir;

	YuemoJsonlWorkspaceRepository repository;

	@BeforeEach
	void setUp() {
		// 重定向基础目录到临时目录，避免污染真实 ~/.yuemoagent/workspaces.json
		WorkspaceLayout.resetBaseDirForTest(tempDir);
		repository = new YuemoJsonlWorkspaceRepository(OBJECT_MAPPER, mock(ApplicationEventPublisher.class));
	}

	/** 新建一个仅用于构造新仓储实例的 mock 发布器 */
	private static ApplicationEventPublisher publisher() {
		return mock(ApplicationEventPublisher.class);
	}

	@Test
	@DisplayName("cwd 不存在时新建并落盘")
	void should_create_when_cwd_absent() {
		Path cwd = tempDir.resolve("projA");
		Workspace candidate = Workspace.create("项目A", cwd);

		WorkspaceUpsert upsert = repository.findOrCreateByCwd(cwd, candidate);

		assertThat(upsert.created()).isTrue();
		assertThat(upsert.workspace().id()).isEqualTo(candidate.id());
		assertThat(repository.findAll()).hasSize(1);
	}

	@Test
	@DisplayName("cwd 已存在时复用既有工作区，不产生重复条目")
	void should_reuse_when_cwd_exists() {
		Path cwd = tempDir.resolve("projA");
		Workspace first = repository.findOrCreateByCwd(cwd, Workspace.create("项目A", cwd)).workspace();

		// 同 cwd 再次请求（候选名不同，模拟重复创建请求）
		WorkspaceUpsert second = repository.findOrCreateByCwd(cwd, Workspace.create("项目A-重复", cwd));

		assertThat(second.created()).isFalse();
		assertThat(second.workspace().id()).isEqualTo(first.id());
		assertThat(second.workspace().name()).isEqualTo("项目A");
		assertThat(repository.findAll()).hasSize(1);
	}

	@Test
	@DisplayName("跨仓储实例（缓存重载）仍按 cwd 复用，文件无重复条目")
	void should_reuse_across_repository_reload() {
		Path cwd = tempDir.resolve("projA");
		Workspace first = repository.findOrCreateByCwd(cwd, Workspace.create("项目A", cwd)).workspace();

		// 模拟后端重启：新实例从 workspaces.json 重新加载缓存
		YuemoJsonlWorkspaceRepository fresh = new YuemoJsonlWorkspaceRepository(OBJECT_MAPPER, publisher());
		WorkspaceUpsert second = fresh.findOrCreateByCwd(cwd, Workspace.create("项目A-重复", cwd));

		assertThat(second.created()).isFalse();
		assertThat(second.workspace().id()).isEqualTo(first.id());
		assertThat(repository.findAll()).hasSize(1);
	}

	@Test
	@DisplayName("cwd 按绝对路径规范化比较，含冗余段路径命中同一工作区")
	void should_match_normalized_cwd() {
		Path cwd = tempDir.resolve("projA");
		repository.findOrCreateByCwd(cwd, Workspace.create("项目A", cwd));

		// 含 . / .. 冗余段的等价路径（归一化后与 cwd 相同）
		Path equivalent = tempDir.resolve("other").resolve("..").resolve("projA");
		WorkspaceUpsert upsert = repository.findOrCreateByCwd(equivalent, Workspace.create("项目A2", equivalent));

		assertThat(upsert.created()).isFalse();
		assertThat(upsert.workspace().name()).isEqualTo("项目A");
		assertThat(repository.findAll()).hasSize(1);
	}

}
