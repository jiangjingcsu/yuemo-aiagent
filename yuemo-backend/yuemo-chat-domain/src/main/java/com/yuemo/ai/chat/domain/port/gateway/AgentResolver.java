package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * Agent 解析器端口 —— 把「command 覆盖 + session 回落 + registry 查找 + 默认回退」整条链路收敛为一次调用。
 * <p>
 * <b>为什么是领域服务而非 Session 方法或编排器内联</b>：
 * </p>
 * <ul>
 * <li>该规则跨多个聚合（Session.agent + AgentRegistry + cwd 上下文），不属于任何单一聚合根 —— DDD
 * 教科书的领域服务标准场景</li>
 * <li>下沉到 Session 会迫使聚合根依赖 AgentRegistry 端口（查询服务），污染聚合根</li>
 * <li>留在编排器则与 {@link Session#resolveModel} 不对称（Model 解析完全下沉，Agent 解析只下沉一半）</li>
 * <li>与项目已有 {@link ChatContextAssembler}/{@link ChatContextInitializer} 端口风格一致（domain
 * port + infra adapter）</li>
 * </ul>
 * <p>
 * <b>职责边界</b>：本端口只负责"解析出当前 turn 应使用的 AgentDefinition"，不负责 ToolWhitelist 构造（工具策略由
 * {@link AgentDefinition} 自身或编排器按场景决定）、不负责 ChatContext 初始化（由 {@link ChatContextAssembler}
 * 负责）。
 * </p>
 */
public interface AgentResolver {

	/**
	 * 解析当前 turn 使用的 Agent。
	 * <p>
	 * 解析链路：
	 * </p>
	 * <ol>
	 * <li>{@link Session#resolveAgentName} 解析名称（command 覆盖优先，回落 session.agent）</li>
	 * <li>名称非空时按名称查找（含 workspace 项目级 Agent）</li>
	 * <li>名称为 null 时回退到默认主 Agent（对齐 opencode：主聊天必须有 agent）</li>
	 * </ol>
	 * @param session 会话聚合根（提供 resolveAgentName，SSOT）
	 * @param commandAgent command 携带的 agent 名称覆盖，可为 null
	 * @param workspace 工作区聚合根（项目级 Agent 查找用，null 表示仅查全局）
	 * @return AgentDefinition；没有任何可用 Agent 时返回 null（由调用方决定是否抛错）
	 */
	AgentDefinition resolve(Session session, String commandAgent, Workspace workspace);

}
