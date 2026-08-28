package com.yuemo.ai.chat.application.result;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.usage.UsageSnapshot;

/**
 * 上下文信息查询结果（application 层 result）。
 * <p>
 * 由 {@code SessionApplicationService.getContextInfo} 产出，供 interface 层
 * {@code ContextInfoResponse} 转换为 REST 响应。 携带 ChatContext 的全量结构化信息：统计快照、系统提示词分段元数据、
 * 消息摘要列表、工具白名单。
 * </p>
 *
 * <p>
 * 字段说明：
 * </p>
 * <ul>
 * <li>{@code estimatedTokens}：当前估算 token 数（含 system 段）</li>
 * <li>{@code tokenThreshold}：压缩阈值</li>
 * <li>{@code maxContextTokens}：模型最大上下文长度（inputMaxTokens，供前端进度条全长）</li>
 * <li>{@code reservedOutputTokens}：预留最大输出 token（maxTokens，供前端进度条预留段）</li>
 * <li>{@code messageCount}：当前消息条数</li>
 * <li>{@code lastCompactionMessageId}：最近一次压缩产出的消息 ID，null 表示从未压缩</li>
 * <li>{@code lastCompactionAt}：最近一次压缩的时间戳 epoch millis，null 表示从未压缩</li>
 * <li>{@code percent}：压缩进度百分比（0-100）</li>
 * <li>{@code systemSections}：系统提示词分段元数据列表，<b>null 表示本次未请求该模块</b>（按模块拉取时省略）</li>
 * <li>{@code ruleSections}：项目规则（rules + Yuemo.md）user 消息分段列表，<b>null 表示本次未请求该模块</b>
 * （按模块拉取时省略，key 为来源文件路径，content 为各文件内容，供前端逐条展示）</li>
 * <li>{@code messages}：消息摘要列表，<b>null 表示本次未请求该模块</b>（按模块拉取时省略，含 textPreview 预览和 fullText
 * 全文，全文供前端悬停查看）</li>
 * <li>{@code allowedTools}：工具白名单，<b>null 表示本次未请求该模块</b>（按模块拉取时省略，含工具名与描述，描述供前端悬停查看）</li>
 * <li>{@code loadedTools}：已加载工具（固定注入 ∪ 搜索模式动态装载），<b>null 表示本次未请求该模块</b>（含工具名与描述， 与
 * {@code allowedTools} 同构；三模式下与白名单差异显著，SEARCH 模式随 turn 动态增长，由 {@code ContextUpdated} SSE
 * 事件驱动前端增量刷新）</li>
 * <li>{@code usage}：真实 token 用量账本快照（与 {@code GET /api/session/{id}/usage}
 * 同源），<b>始终返回</b>。turn 执行中为容器内实时账本，turn 空闲为持久化基线；前端每次拉取 contextInfo 即可同步刷新用量展示</li>
 * </ul>
 *
 * <p>
 * <b>按模块拉取</b>：调用方可传 {@code Set<ChangedSection>} 指定只构建哪些模块， 未请求的模块字段返回 null，统计快照始终构建。
 * 前端收到响应后将非 null 字段合并到本地缓存，null 字段保留旧值。 全量拉取（sections 为 null 或包含全部三个）时所有字段非 null。
 * </p>
 *
 * @param estimatedTokens 当前估算 token 数
 * @param tokenThreshold 压缩阈值
 * @param maxContextTokens 模型最大上下文长度（inputMaxTokens）
 * @param reservedOutputTokens 预留最大输出 token（maxTokens）
 * @param messageCount 消息条数
 * @param lastCompactionMessageId 最近一次压缩的消息 ID，可为 null
 * @param lastCompactionAt 最近一次压缩的时间戳 epoch millis，可为 null
 * @param percent 压缩进度百分比（0-100）
 * @param systemSections 系统提示词分段元数据列表，null 表示未请求该模块
 * @param ruleSections 项目规则（rules + Yuemo.md）user 消息分段列表，null 表示未请求该模块
 * @param messages 消息摘要列表，null 表示未请求该模块
 * @param allowedTools 工具白名单，null 表示未请求该模块
 * @param loadedTools 已加载工具（固定注入 ∪ 动态装载），null 表示未请求该模块
 * @param usage 真实 token 用量账本快照，始终返回（null 表示无任何用量记录）
 */
public record ContextResult(long estimatedTokens, long tokenThreshold, long maxContextTokens, long reservedOutputTokens,
		int messageCount, CompactionId lastCompactionMessageId, Long lastCompactionAt, int percent,
		List<SectionInfo> systemSections, List<SectionInfo> ruleSections, List<MessageSummary> messages,
		List<ToolInfo> allowedTools, List<ToolInfo> loadedTools, UsageSnapshot usage) {

	/**
	 * 系统提示词分段元数据。
	 *
	 * @param key 段落标识（如 IDENTITY/RULES/AGENTS 等）
	 * @param textLength 段落文本长度
	 * @param content 段落完整文本内容（供前端悬停查看全文）
	 */
	public record SectionInfo(String key, int textLength, String content) {
	}

	/**
	 * 消息摘要（含全文，供前端悬停查看）。
	 *
	 * @param messageId 消息
	 * ID（多态：PromptMessageId/AssistantMessageId/CompactionId/ReasoningId/ToolCallId
	 * 的字符串形式，详见 ChatContextMessage）
	 * @param role 消息角色（USER/ASSISTANT/TOOL/SYSTEM/COMPACTION）
	 * @param textPreview 文本预览（截断前 100 字符，用于列表展示）
	 * @param fullText 完整消息文本（供前端悬停查看全文）
	 * @param toolCallsCount 工具调用数量（assistant 消息携带）
	 * @param toolResponsesCount 工具响应数量（tool 消息携带）
	 */
	public record MessageSummary(String messageId, String role, String textPreview, String fullText, int toolCallsCount,
			int toolResponsesCount) {
	}

	/**
	 * 工具信息（含描述，供前端悬停查看）。
	 *
	 * @param name 工具名
	 * @param description 工具描述
	 */
	public record ToolInfo(String name, String description) {
	}

}
