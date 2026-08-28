package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolDefinition;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.ContextCompactor;
import com.yuemo.ai.chat.domain.port.gateway.TokenEstimatorPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryCompactionHook;

/**
 * {@link ChatContext} 装配输入 —— 由 Assembler 在每个 turn 求值后传入，聚合根据此在内部创建全部 5 个组件。
 * <p>
 * <b>定位</b>：纯数据载体，不携带任何求值/构建逻辑。所有字段都是 Assembler 在 {@code initialize} 中
 * 已求完值的<b>最终输入</b>（系统提示词分段、规则消息、工具白名单与定义、序列化能力、压缩/运行时端口、 会话
 * ID），{@link ChatContext#create(ChatContextDependencies)} 只做物理组装（new 各组件 + 注入）。
 * </p>
 * <p>
 * <b>职责分工</b>：
 * </p>
 * <ul>
 * <li>提示词侧：{@code systemSections}/{@code userSections}（Assembler 按通道分区后的最终结果）</li>
 * <li>内容侧：{@code toolWhitelist}/{@code toolDefinitions}</li>
 * <li>序列化侧：{@code inputSerializer}/{@code structuredSerializer}（由 Assembler 用
 * ObjectMapper 求值）</li>
 * <li>端口侧：{@code contextCompactor}/{@code tokenEstimator}/{@code eventPublisher}（domain
 * 端口依赖倒置）</li>
 * <li>记忆侧：{@code memoryCompactionHook}（压缩完成后保存摘要为 SESSION_SUMMARY，可为 null）</li>
 * <li>标识：{@code sessionId}</li>
 * </ul>
 *
 * @param sessionId 会话 ID（CompactionEngine 发布事件用）
 * @param systemSections SYSTEM 通道提示词分段列表（SystemPromptStore 初始输入）
 * @param userSections USER 通道提示词分段列表（rules/Yuemo.md + 环境，UserPromptStore 初始输入）
 * @param toolWhitelist 工具白名单（ToolStore 初始输入）
 * @param toolDefinitions 工具定义列表（ToolStore 初始输入，由 toolRegistry 求值）
 * @param fixedToolNames 固定注入 tools 数组的工具名集合（ToolStore 初始输入，由 Assembler 经
 * HiddenToolClassifier 计算、ToolStore 内部稳定排序）
 * @param dynamicToolNames 重启后从 session 预装载的已搜索动态工具名集合（ToolStore 初始输入，仅 SEARCH 模式非空）
 * @param inputSerializer 工具入参 JSON 序列化器（MessageStore 构造依赖）
 * @param structuredSerializer 结构化数据 JSON 序列化器（MessageStore 构造依赖）
 * @param contextCompactor 压缩内核端口（CompactionEngine 构造依赖）
 * @param tokenEstimator Token 估算器端口（CompactionEngine 构造依赖）
 * @param eventPublisher 事件发布器（CompactionEngine 构造依赖）
 * @param memoryCompactionHook 记忆压缩钩子（CompactionEngine 构造依赖，可为 null）
 */
public record ChatContextDependencies(SessionId sessionId, List<PromptSection> systemSections,
		List<PromptSection> userSections, ToolWhitelist toolWhitelist, List<ToolDefinition> toolDefinitions,
		Set<String> fixedToolNames, Set<String> dynamicToolNames, Function<Map<String, Object>, String> inputSerializer,
		Function<Object, String> structuredSerializer, ContextCompactor contextCompactor,
		TokenEstimatorPort tokenEstimator, EventPublisher eventPublisher, MemoryCompactionHook memoryCompactionHook) {

}