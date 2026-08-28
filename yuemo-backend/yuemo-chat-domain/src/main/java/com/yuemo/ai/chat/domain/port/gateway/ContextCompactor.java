package com.yuemo.ai.chat.domain.port.gateway;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.yuemo.ai.chat.domain.enums.CompactionReason;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.CompactionResult;
import com.yuemo.ai.chat.domain.model.chatcontext.ContextWindowInfo;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

/**
 * 上下文压缩内核端口。
 * <p>
 * 两条压缩路径共用此内核：
 * </p>
 * <ul>
 * <li>自动压缩：{@code CompactionEngine} 在 doBeforeStream 钩子内同步阻塞调用</li>
 * <li>手动压缩：{@code SessionCommandHandler} 在 turn 之间调用</li>
 * </ul>
 * <p>
 * 压缩阈值全部自包含在此内核中，调用方不再自行估算 token 或比较阈值。
 * </p>
 * <p>
 * <b>新设计</b>：直接消费 {@link ChatContextMessage}，废弃 {@code CompactableMessage} 中间层。
 * 压缩边界识别通过 {@link com.yuemo.ai.chat.domain.enums.ChatMessageRole#COMPACTION} 角色判断（无需额外
 * compactionMarker 字段）。
 * </p>
 *
 * <p>
 * 四层递进裁剪/压缩：
 * </p>
 * <ul>
 * <li>Layer 0 {@link #applyToolResultBudget}：per-turn 聚合预算裁剪，零 LLM 调用，对同 turn 内 tool_result 聚合超预算的落盘+preview</li>
 * <li>Layer 1 {@link #microcompact}：规则裁剪，零 LLM 调用，标记旧 tool 输出为 cleared</li>
 * <li>Layer 2 {@link #compactIfNeeded}：LLM 摘要，超 autoCompact 阈值触发</li>
 * <li>Layer 3 {@link #compactIfNeeded} 内部兜底：超 hardLimit 阈值强制全量摘要（recent 为空）</li>
 * </ul>
 *
 * <p>
 * 压缩协议时序：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Caller as 调用方
 *     participant CC as ContextCompactor (port)
 *     participant Impl as SpringAiContextCompactor
 *     participant LLM as AI Provider
 *
 *     Caller->>CC: microcompact(messages)
 *     CC-->>Caller: Set<callId> 待清理
 *
 *     Caller->>CC: compactIfNeeded(messages, reason, model, systemTokens, onStarted)
 *     CC->>Impl: 委托执行
 *
 *     Note over Impl: 1. 找最后一条 COMPACTION 消息 -> previousSummary
 *     Note over Impl: 2. 收集未压缩原文（COMPACTION 之后，跳过 SYSTEM）
 *     Note over Impl: 3. resolveThresholds(model): 三档阈值
 *     Note over Impl: 4. 超硬上限? Layer 3 : Layer 2 分层切分
 *     Note over Impl: 5. LLM 生成摘要 = f(旧摘要, 待压缩段)
 *     Impl->>LLM: 流式调用
 *     LLM-->>Impl: 摘要 delta
 *
 *     Note over Impl: 6. 阻塞聚合 + 计算 recent tokens
 *
 *     Impl-->>CC: CompactionResult(summary + recentMessages + recentTokens)
 *     CC-->>Caller: 返回
 * ```
 * @formatter:on
 */
public interface ContextCompactor {

	/**
	 * 判定当前模型是否开启推理内容回传（{@code pushReasoningToLlm} 配置开关）。
	 * <p>
	 * 供压缩链路 token 估算口径使用：仅当推理内容真实回传给 LLM 时才计入 token 估算 （未回传的 reasoning
	 * 不占用上下文窗口，计入会导致估算虚高、压缩提前触发）。与 {@code YuemoToolCallingAdvisor} 的回传 gate 同一配置源，保证「计量口径
	 * = 回传口径」。
	 * </p>
	 * @param model 当前模型选择，可为 null（未匹配到模型定义时按 false 保守处理）
	 * @return true 表示该模型的推理内容会回传给 LLM（token 估算应计入 reasoning）
	 */
	boolean pushReasoningToLlm(ModelSelector model);

	/**
	 * 判断并执行压缩（自动压缩主入口）：内部只做一次边界解析，超阈值才压缩。
	 * @param messages 当前 LLM 视图消息列表
	 * @param reason 压缩原因（AUTO 自动 / MANUAL 手动）
	 * @param model 当前模型选择（用于计算百分比阈值），可为 null（走固定回退）
	 * @param systemTokens system 段累计 token 数（由调用方按 SystemPromptStore 估算，纳入压缩阈值判断）
	 * @param onStarted 确认需要压缩、在调用 LLM 之前触发的回调（用于推送 CompactionStarted），null 忽略
	 * @return 压缩结果，empty 表示无需压缩（未超阈值）
	 */
	Optional<CompactionResult> compactIfNeeded(List<ChatContextMessage> messages, CompactionReason reason,
			ModelSelector model, long systemTokens, Runnable onStarted);

	/**
	 * 基于模型窗口计算的自动压缩 token 阈值。
	 * <p>
	 * 供 CompactionEngine 增量游标粗筛用：engine 增量估算全量 messages token，超此阈值才调
	 * {@link #compactIfNeeded} 精确判断，避免每个 step 全量重建+遍历。
	 * </p>
	 * @param model 当前模型选择，可为 null（走固定默认窗口回退）
	 */
	long tokenThreshold(ModelSelector model);

	/**
	 * 警告阈值（超此推送 CompactionWarning 提示前端上下文即将满）。
	 * @param model 当前模型选择，可为 null（走固定回退）
	 */
	long warningThreshold(ModelSelector model);

	/**
	 * 缓存 TTL 时长（分钟），供 CompactionEngine 判断 Layer 1 微压缩的缓存冷热。
	 * <p>
	 * 距上次成功请求超过该时长视为缓存已冷，此时清理旧工具结果不产生额外缓存 miss；缓存热时跳过 Layer 1 避免 破坏前缀缓存（对齐 Claude Code
	 * time-based microcompact 的 60 分钟缓存 TTL 对齐）。
	 * </p>
	 */
	int cacheTtlMinutes();

	/**
	 * 计算当前上下文窗口信息（窗口构成 + 三档阈值 + 切分预算）。
	 * <p>
	 * 由 {@code ContextWindowRules} 唯一规则源产出，压密触发与前端快照共用同一份窗口数据， 保证右侧栏展示的阈值与真实压缩触发完全一致。
	 * </p>
	 * @param model 当前模型选择，可为 null（走固定回退）
	 * @return 不可变上下文窗口信息
	 */
	ContextWindowInfo contextWindow(ModelSelector model);

	/**
	 * 执行上下文压缩，阻塞聚合完整 summary。
	 * <p>
	 * 内部流程：找最后一条 COMPACTION 消息取旧摘要 → 收集未压缩原文 → 分层切分（Nu user + Ns step 并集） → LLM
	 * 生成新摘要（参考旧摘要） → 返回结果。
	 * </p>
	 * @param messages 当前 LLM 视图消息列表
	 * @param reason 压缩原因
	 * @param model 当前模型选择，可为 null（走固定回退）
	 * @return 压缩结果
	 */
	CompactionResult compact(List<ChatContextMessage> messages, CompactionReason reason, ModelSelector model);

	/**
	 * Layer 0 per-turn 聚合预算裁剪（ToolResultBudget）：零 LLM 调用，对同 turn 内 tool_result
	 * 聚合大小超预算的进行落盘+preview 替换。
	 * <p>
	 * 扫描当前 turn 的 fresh（budgetSeenAt==null && clearedAt==null）tool_result，计算聚合 token 数。
	 * 超过 perTurnBudgetTokens 阈值时，按单条结果 token 数从大到小选 fresh 结果，落盘到 ToolOutputStore 目录并替换为
	 * preview（文件路径+双端预览），直到聚合大小降到预算内。
	 * </p>
	 * <p>
	 * 定稿冻结（seenIds，对齐 Claude Code ContentReplacementState.seenIds）：本次扫描的所有 fresh 结果
	 * 无论是否被裁剪都标记 budgetSeenAt，之后不再进入预算裁剪。被裁剪的 preview 内容直接替换
	 * toolResponses.responseData；已定稿（含已发送过的）结果永不被二次改写，保证 prompt 前缀缓存稳定。
	 * </p>
	 * @param messages 当前 LLM 视图消息列表
	 * @param cwd 工作区主工作目录（用于定位项目级 tool-output 目录，落盘超预算结果）
	 * @param sessionId 会话 ID（用于定位 per-session 外置子目录，生命周期与 session 一致）
	 * @return {@link ToolResultBudgetResult}：{@code replaced} 为 callId → preview
	 * 映射（需裁剪的）， {@code frozen} 为本次定稿的全部 fresh callId（含 replaced）。调用方调
	 * {@code MessageStore.markToolResultsBudgeted}（replaced）与
	 * {@code MessageStore.markBudgetSeen} （frozen）实际标记
	 */
	ToolResultBudgetResult applyToolResultBudget(List<ChatContextMessage> messages, Path cwd, SessionId sessionId);

	/**
	 * Layer 0 预算裁剪结果：replaced（需裁剪的 callId → preview）+ frozen（本次定稿的全部 fresh callId）。
	 *
	 * @param replaced callId → preview 文本映射（tool 消息的 messageId 即为 callId），空 Map 表示无需裁剪
	 * @param frozen 本次被检查定稿的 fresh callId 集合（含 replaced 中已裁剪的），调用方须标记 budgetSeenAt
	 */
	record ToolResultBudgetResult(Map<String, String> replaced, Set<String> frozen) {
	}

	/**
	 * Layer 1 规则裁剪（Microcompact）：零 LLM 调用，标记旧 tool 输出为 cleared。
	 * <p>
	 * 找最后一条 COMPACTION 消息之后的白名单内、未清理的 tool 消息，保留最近 N 条，其余标记清理。 返回待清理的 callId 集合，由调用方调
	 * {@code MessageStore.markToolOutputsCleared} 实际标记。
	 * </p>
	 * @param messages 当前 LLM 视图消息列表
	 * @return 待清理的 callId 集合，空集表示无需清理
	 */
	Set<String> microcompact(List<ChatContextMessage> messages);

	/**
	 * 判断当前消息列表是否超过硬上限阈值（Layer 3 触发条件）。
	 * @param messages 当前 LLM 视图消息列表
	 * @param model 当前模型选择，可为 null（走固定回退）
	 * @return true 表示超过硬上限，需要强制全量摘要
	 */
	boolean isOverflow(List<ChatContextMessage> messages, ModelSelector model);

}
