package com.yuemo.ai.chat.domain.model.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * Session 权限模式默认语义测试 —— 验证 null 回退统一为 DEFAULT（不再走 BYPASS_PERMISSIONS 兜底）。
 * <p>
 * 与 {@link Session#switchPermissionMode} 的 null→DEFAULT 语义保持一致，消除「构造器 BYPASS / switch
 * DEFAULT」的不一致；同时保证旧数据 reconstitute 与子 agent 创建（null 权限）的安全兜底。
 * </p>
 */
@DisplayName("Session 权限模式默认语义（null 回退 DEFAULT）")
class SessionPermissionModeDefaultTest {

	@Test
	@DisplayName("主会话 create 未指定权限模式时默认 DEFAULT")
	void shouldDefaultToDefaultWhenCreateWithoutPermissionMode() {
		Session session = Session.create(Workspace.create("测试工作区", Path.of(".")), "agent", null);
		assertThat(session.permissionMode()).isEqualTo(PermissionMode.DEFAULT);
	}

	@Test
	@DisplayName("子 agent 未继承权限模式（null）时默认 DEFAULT")
	void shouldDefaultToDefaultForSubagentNullPermissionMode() {
		Session parent = Session.create(Workspace.create("测试工作区", Path.of(".")), "agent", null);
		ParentInfo parentInfo = new ParentInfo(parent.id(), TurnId.create(), StepId.create(), TurnId.create(), "coder",
				1, "测试子任务");
		Session child = Session.createSubagent(parentInfo, parent.workspaceId(), "coder",
				ModelSelector.of("anthropic", "claude-x"), null, parent.toolMode());
		assertThat(child.permissionMode()).isEqualTo(PermissionMode.DEFAULT);
	}

	@Test
	@DisplayName("reconstitute 旧数据无权限模式（null）时回退 DEFAULT")
	void shouldDefaultToDefaultWhenReconstituteNullPermissionMode() {
		Session session = Session.create(Workspace.create("测试工作区", Path.of(".")), "agent", null);
		Session restored = Session.reconstitute(session.id(), session.title(), session.status(), session.workspaceId(),
				session.subpath(), session.agent(), session.model(), null, session.prePlanMode(), session.timestamps(),
				session.revert(), session.parentInfo(), session.lastCompactionCursor(), session.ttsEnabled(),
				session.toolMode(), session.dynamicToolNames());
		assertThat(restored.permissionMode()).isEqualTo(PermissionMode.DEFAULT);
	}

}
