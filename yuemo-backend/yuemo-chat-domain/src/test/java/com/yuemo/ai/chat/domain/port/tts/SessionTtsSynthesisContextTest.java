package com.yuemo.ai.chat.domain.port.tts;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

import org.junit.jupiter.api.Test;

/**
 * SessionTtsSynthesisContext 测试 —— 验证
 * audioPathPrefix/aggregateId/sessionId/parentSessionId 映射。
 */
class SessionTtsSynthesisContextTest {

	private static final SessionId SID = SessionId.of("ses_1");

	private static final SessionId PARENT_SID = SessionId.of("ses_main");

	private static final TurnId TURN = TurnId.of("turn_1");

	private static final StepId STEP = StepId.of("step_1");

	@Test
	void audioPathPrefix只含turnAndStep() {
		TtsSynthesisContext ctx = new SessionTtsSynthesisContext(WorkspaceId.generate(), SID, PARENT_SID, TURN, STEP);
		assertThat(ctx.audioPathPrefix()).isEqualTo("turn_1/step_1");
	}

	@Test
	void aggregateId返回sessionId值() {
		TtsSynthesisContext ctx = new SessionTtsSynthesisContext(WorkspaceId.generate(), SID, PARENT_SID, TURN, STEP);
		assertThat(ctx.aggregateId()).isEqualTo("ses_1");
	}

	@Test
	void sessionIdAndParentSessionId透出() {
		TtsSynthesisContext ctx = new SessionTtsSynthesisContext(WorkspaceId.generate(), SID, PARENT_SID, TURN, STEP);
		assertThat(ctx.sessionId()).isEqualTo(SID);
		assertThat(ctx.parentSessionId()).isEqualTo(PARENT_SID);
	}

}