package com.yuemo.ai.chat.domain.port.workflow;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;

/**
 * workflow 脚本 {@code agent()} hook 的子代理后端端口。
 * <p>
 * 由 application 层实现（复用现有 {@code onInvokeSubagent} 机制），engine 层只依赖本接口，
 * 不感知子代理如何执行。调用为<b>同步阻塞</b>语义——引擎在虚拟线程上调起， 允许阻塞等待子代理完成。
 * </p>
 */
public interface WorkflowAgentPort {

	/**
	 * 执行一次子代理调用并阻塞等待结果。
	 * @param call 子代理调用参数
	 * @return 三态结果（ok / skipped / dead）
	 */
	AgentRunResult run(WorkflowAgentCall call);

	/**
	 * 一次 {@code agent()} 的调用参数（引擎解析脚本 opts 后构造）。
	 *
	 * @param prompt 子代理指令
	 * @param schema JSON Schema（提供时要求子代理返回校验对象；可为 null）
	 * @param model 模型别名（可为 null = 使用会话主模型）
	 * @param maxTokens 输出 token 上限（可为 null = 后端默认）
	 * @param agentType 子代理类型（AgentRegistry 查找名；null = workflow 默认 worker）
	 */
	record WorkflowAgentCall(String prompt, Object schema, String model, Integer maxTokens, String agentType) {

	}

}