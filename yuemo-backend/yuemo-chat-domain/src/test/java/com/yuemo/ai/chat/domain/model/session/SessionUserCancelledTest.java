package com.yuemo.ai.chat.domain.model.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * Session.endTurnWithUserCancelled 测试 —— 验证用户取消时产出 TurnEnded(USER_CANCELLED)。
 * <p>
 * 纯领域测试，通过 Session 现有公开 API（create + startTurn）准备状态，不修改被测类。
 * </p>
 */
class SessionUserCancelledTest {

	private static final ModelSelector MODEL = ModelSelector.of("test-provider", "test-model");

	/** 构造一个处于 ACTIVE 且有进行中 turn 的 Session */
	private static Session activeSessionWithTurn() {
		Session session = Session.create(Workspace.create("测试工作区", Path.of(".")), "agent", MODEL);
		AgentSnapshot agentSnapshot = new AgentSnapshot("agent", MODEL.model(), 0,
				new ToolPermissions(Set.of(), Set.of(), Set.of()));
		session.startTurn(PromptMessageId.create(), agentSnapshot, MODEL, null);
		return session;
	}

	@Test
	void endTurnWithUserCancelled产出USER_CANCELLED的TurnEnded() {
		Session session = activeSessionWithTurn();

		SessionEvent event = session.endTurnWithUserCancelled();

		assertThat(event).isInstanceOf(TurnEnded.class);
		TurnEnded ended = (TurnEnded) event;
		assertThat(ended.endReason()).isEqualTo(TurnEndReason.USER_CANCELLED);
	}

	@Test
	void endTurnWithUserCancelled清空activeTurn() {
		Session session = activeSessionWithTurn();
		TurnId turnId = session.currentTurnId();
		assertThat(turnId).isNotNull();

		session.endTurnWithUserCancelled();

		assertThat(session.currentTurnId()).isNull();
	}

}