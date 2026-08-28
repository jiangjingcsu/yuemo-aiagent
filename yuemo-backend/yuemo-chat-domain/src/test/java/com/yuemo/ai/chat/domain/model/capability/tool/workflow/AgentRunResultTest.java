package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link AgentRunResult} 三态结果模型单元测试。
 * <p>
 * 验证 ok / skipped / dead 三态的构造与访问器，以及 sealed 的穷尽 switch（编译期保证无第四态）。 序列化 roundtrip 由 infra
 * 层 journal 存储测试覆盖（domain 测试不引入 databind）。
 * </p>
 */
@DisplayName("子代理结果三态模型")
class AgentRunResultTest {

	@Test
	void ok携带输出与token计数() {
		AgentRunResult.Ok ok = new AgentRunResult.Ok("done", 42);

		assertThat(ok.output()).isEqualTo("done");
		assertThat(ok.outputTokens()).isEqualTo(42);
	}

	@Test
	void dead携带死因与详情() {
		AgentRunResult.Dead dead = new AgentRunResult.Dead(AgentRunResult.DeadReason.NO_STRUCTURED_OUTPUT,
				"preview...");

		assertThat(dead.reason()).isEqualTo(AgentRunResult.DeadReason.NO_STRUCTURED_OUTPUT);
		assertThat(dead.detail()).isEqualTo("preview...");
	}

	@Test
	void 三态可用sealed穷尽switch() {
		AgentRunResult result = switch (pick(0)) {
			case AgentRunResult.Ok ok -> new AgentRunResult.Ok(ok.output(), ok.outputTokens());
			case AgentRunResult.Skipped skipped -> new AgentRunResult.Skipped();
			case AgentRunResult.Dead dead -> new AgentRunResult.Dead(dead.reason(), dead.detail());
		};

		assertThat(result).isInstanceOf(AgentRunResult.Ok.class);
	}

	@Test
	void deadReason枚举完整() {
		assertThat(AgentRunResult.DeadReason.values()).containsExactlyInAnyOrder(
				AgentRunResult.DeadReason.NO_STRUCTURED_OUTPUT, AgentRunResult.DeadReason.RUN_AGENT_THREW,
				AgentRunResult.DeadReason.UNKNOWN);
	}

	/** 测试辅助：按序号造一个 ok 结果。 */
	private AgentRunResult pick(int i) {
		return new AgentRunResult.Ok(i, 0);
	}

}