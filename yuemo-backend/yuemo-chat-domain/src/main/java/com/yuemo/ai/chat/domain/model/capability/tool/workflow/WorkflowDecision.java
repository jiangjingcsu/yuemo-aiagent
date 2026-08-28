package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * Workflow 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link WorkflowToolPolicy#decide} 在领域校验通过后返回，{@code WorkflowToolExecutor} 通过
 * {@code switch} 穷尽匹配唯一子类型 {@link ExecuteWorkflow}，执行脚本持久化与（未来的）脚本执行。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：permits 单一子类型 {@link ExecuteWorkflow}。Workflow 决策路径稳定 （校验通过即执行），sealed
 * 带来的编译期穷尽检查收益大于开闭原则的让步。未来若新增分流 （如「resume 请求」），需修改本接口的 permits 列表。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：{@link ExecuteWorkflow}
 * 携带原始输入字段（script/scriptPath/name/args/resumeFromRunId）， 执行器自行按优先级解析脚本来源（scriptPath &gt;
 * script &gt; name），无需回溯 {@code ToolCallRequest}。 Policy 仅做参数合法性校验，不做脚本读取/查找等 IO 操作。
 * </p>
 */
public sealed interface WorkflowDecision extends Decision permits WorkflowDecision.ExecuteWorkflow {

	/**
	 * 执行工作流决策（校验通过的唯一决策类型）。
	 * <p>
	 * 携带原始输入字段，执行器按优先级 {@code scriptPath > script > name} 解析脚本来源：
	 * </p>
	 * <ul>
	 * <li>{@code scriptPath}：从文件读取（workspace.resolveSafe 路径校验）</li>
	 * <li>{@code script}：直接使用传入脚本</li>
	 * <li>{@code name}：从全局/项目级 workflows 目录查找预定义工作流</li>
	 * </ul>
	 *
	 * @param args 可选输入值，暴露给脚本作为全局变量（任意 JSON 值）
	 * @param name 预定义工作流名称（scriptPath/script 均未提供时使用）
	 * @param resumeFromRunId 恢复先前运行的 ID（Policy 校验格式合法，执行器处理 resume 逻辑）
	 * @param script 自包含工作流脚本（scriptPath 未提供时使用）
	 * @param scriptPath 磁盘脚本文件路径（优先级最高）
	 * @param maxConcurrency 并发槽数（1..16，null = 默认 3）
	 */
	record ExecuteWorkflow(Object args, String name, String resumeFromRunId, String script, String scriptPath,
			Integer maxConcurrency) implements WorkflowDecision {

	}

}
