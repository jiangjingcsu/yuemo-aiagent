package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * 子代理调用结果（三态模型，对齐 Claude Code 的 {@code AgentRunResult}）。
 * <p>
 * <b>三态语义</b>：
 * </p>
 * <ul>
 * <li>{@link Ok}：成功，{@code output} 为文本或已校验的对象，{@code outputTokens} 计入 workflow 预算</li>
 * <li>{@link Skipped}：用户/宿主跳过本次调用，脚本侧等价于返回 null</li>
 * <li>{@link Dead}：调用了但未产出可用结果（无结构化输出 / 后端抛错），带 {@link DeadReason} 供 retry 日志与面板审计；hook
 * 层会先自动重试一次，仍失败则降级为此值，不拖垮整个 workflow</li>
 * </ul>
 * <p>
 * <b>序列化</b>：聚合 Jackson 注解（com.fasterxml.jackson.annotation 纯注解包，domain 层已依赖）， journal
 * 落盘时按 {@code kind} 判别子类型反序列化。{@code output} 的运行时类型由调用方保证 （文本 String 或 JSON 兼容对象），infra
 * 层序列化时按实际类型编码。
 * </p>
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({ @JsonSubTypes.Type(value = AgentRunResult.Ok.class, name = "ok"),
		@JsonSubTypes.Type(value = AgentRunResult.Skipped.class, name = "skipped"),
		@JsonSubTypes.Type(value = AgentRunResult.Dead.class, name = "dead") })
public sealed interface AgentRunResult {

	/**
	 * 成功结果。
	 *
	 * @param output 输出内容：文本 String 或已校验的对象（schema 模式）
	 * @param outputTokens 本次调用消耗的输出 token 数（预算计数用；>0 才累加）
	 */
	record Ok(Object output, int outputTokens) implements AgentRunResult {

	}

	/** 跳过结果：脚本侧 hook 返回 null。 */
	record Skipped() implements AgentRunResult {

	}

	/**
	 * 死亡结果：调用了但未产出可用结果。
	 *
	 * @param reason 死因分类（供重试日志 / 面板展示）
	 * @param detail 详情（错误消息或末段文本预览），不超过 200 字符
	 */
	record Dead(DeadReason reason, String detail) implements AgentRunResult {

	}

	/** 死亡原因分类（对齐 Claude Code 的死因枚举）。 */
	enum DeadReason {

		/** 子代理正常结束但最终文本未产出可用 JSON 对象（schema 模式） */
		NO_STRUCTURED_OUTPUT,
		/** 子代理后端抛了非 abort 异常（API 失败 / 上下文溢出 / 运行时错误） */
		RUN_AGENT_THREW,
		/** 未分类（兼容旧 journal / 第三方后端） */
		UNKNOWN

	}

}