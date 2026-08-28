package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.yuemo.ai.chat.domain.constants.CompactionConstants;
import com.yuemo.ai.chat.domain.enums.BuiltinAgentId;
import com.yuemo.ai.chat.domain.enums.ChatMessageRole;
import com.yuemo.ai.chat.domain.enums.CompactionReason;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.CompactionResult;
import com.yuemo.ai.chat.domain.model.chatcontext.ContextWindowInfo;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.executor.HiddenAgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ContextCompactor;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatModelRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 上下文压缩内核实现。
 * <p>
 * 两条压缩路径共用此实现：
 * </p>
 * <ul>
 * <li>自动压缩：{@code CompactionEngine} 在 doBeforeStream 同步阻塞调用</li>
 * <li>手动压缩：{@code SessionCommandHandler} 在 turn 之间调用</li>
 * </ul>
 * <p>
 * 压缩阈值全部自包含在此实现中，调用方不再自行估算 token 或比较阈值。 阈值参数通过
 * {@link BusinessConfigPort} 运行时读取生效快照（yml 默认 + json 覆盖），PATCH 后立即生效。
 * </p>
 * <p>
 * 三档阈值（warning / autoCompact / hardLimit）基于模型窗口 × 百分比动态计算。 当前 ModelSelector
 * 不携带 contextLimit 信息，统一走固定回退（详见 {@link #resolveThresholds}）。
 * </p>
 * <p>
 * 边界标记机制：{@link ChatMessageRole#COMPACTION} 角色消息作为边界， 下次压缩时从最后一条 COMPACTION 消息之后
 * 收集未压缩原文，避免重复压缩。新摘要参考旧摘要（previousSummary）生成， 防止早期信息丢失。
 * </p>
 * <p>
 * LLM 调用委托 {@link HiddenAgentExecutor} 统一执行（agent 解析 / model 解析 / 流式聚合均由其内部处理）， 本类只负责压缩边界解析、token 预算式切分、prompt 文本组装。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["List<ChatContextMessage> + ModelSelector"] --> B["找最后一条 COMPACTION 消息 -> previousSummary"]
 *     B --> C["收集未压缩原文(COMPACTION 之后, 跳过 SYSTEM)"]
 *     C --> D["resolveThresholds(model): 三档阈值"]
 *     D --> E{"tokens > autoCompactThreshold?"}
 *     E -- 否 --> Z["返回 empty"]
 *     E -- 是 --> F{"tokens > hardLimitThreshold?"}
 *     F -- 是 --> G["Layer 3: splitIdx=0 全量进 head"]
 *     F -- 否 --> H["token 预算式切分: select(tailTurns, preserveRecentTokens)"]
 *     G --> I["待压缩段 + 近端段"]
 *     H --> I
 *     I --> J["构造 userPrompt(含 previous-summary 标签)"]
 *     J --> K["hiddenAgentExecutor.execute"]
 *     K --> L["阻塞返回完整 summary"]
 *     I --> M["TokenEstimator 算 recent tokens"]
 *     L --> N["CompactionResult"]
 *     M --> N
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
@Slf4j
@Component
public class SpringAiContextCompactor implements ContextCompactor {

	private final BusinessConfigPort businessConfigPort;

	private final HiddenAgentExecutor hiddenAgentExecutor;

	/** 上下文窗口计算规则（唯一规则源）：窗口构成 + 三档阈值 + 切分预算全部由它产出 */
	private final ContextWindowRules contextWindowRules;

	/** 工具输出外置存储：Layer 0 预算裁剪时把超预算结果落盘 + 生成双端 preview */
	private final ToolOutputStore toolOutputStore;

	/** ChatModel 注册中心：查询 per-model 的 pushReasoningToLlm 用于推理计量口径 */
	private final ChatModelRegistry chatModelRegistry;

	public SpringAiContextCompactor(BusinessConfigPort businessConfigPort, HiddenAgentExecutor hiddenAgentExecutor,
			ContextWindowRules contextWindowRules, ToolOutputStore toolOutputStore,
			ChatModelRegistry chatModelRegistry) {
		this.businessConfigPort = businessConfigPort;
		this.hiddenAgentExecutor = hiddenAgentExecutor;
		this.contextWindowRules = contextWindowRules;
		this.toolOutputStore = toolOutputStore;
		this.chatModelRegistry = chatModelRegistry;
	}

	/**
	 * 读取当前生效的压缩配置（yml 默认 + json 覆盖合并结果，每次调用拿最新快照）。
	 * <p>
	 * yml 应完整提供 chat.compaction 段默认值；若 yml/chat 段为 null 会抛 NPE 暴露配置错误。
	 * </p>
	 */
	private ChatSettings.Compaction compactionConfig() {
		return businessConfigPort.current().chat().compaction();
	}

	@Override
	public long tokenThreshold(ModelSelector model) {
		return contextWindowRules.resolve(model).autoCompactThreshold();
	}

	@Override
	public long warningThreshold(ModelSelector model) {
		return contextWindowRules.resolve(model).warningThreshold();
	}

	@Override
	public int cacheTtlMinutes() {
		Integer ttl = compactionConfig().cacheTtlMinutes();
		return ttl != null ? ttl : CompactionConstants.DEFAULT_CACHE_TTL_MINUTES;
	}

	@Override
	public ContextWindowInfo contextWindow(ModelSelector model) {
		return contextWindowRules.resolve(model);
	}

	@Override
	public boolean pushReasoningToLlm(ModelSelector model) {
		// 与 YuemoToolCallingAdvisor.resolvePushReasoning 同口径：未匹配到模型定义按 false 保守处理。
		// 模型定义经 ChatModelRegistry 获取（与 ContextWindowRules 窗口计算同源，保证计量口径一致）。
		return chatModelRegistry.currentSettings()
			.findModelDefinition(model)
			.map(ChatSettings.ModelDefinition::pushReasoningToLlm)
			.orElse(false);
	}

	@Override
	public Optional<CompactionResult> compactIfNeeded(List<ChatContextMessage> messages, CompactionReason reason,
			ModelSelector model, long systemTokens, Runnable onStarted) {
		CompactionBoundary boundary = resolveBoundary(messages);
		// 推理回传 gate：仅回传给 LLM 的 reasoning 才计入 token 估算（口径 = ChatContextMessageConverter
		// 回传口径）
		boolean pushReasoning = pushReasoningToLlm(model);
		long tokens = TokenEstimator.INSTANCE.estimate(boundary.previousSummary());
		for (ChatContextMessage msg : boundary.uncompressed()) {
			tokens += TokenEstimator.INSTANCE.estimate(msg.tokenSourceText(pushReasoning));
		}
		// system 段纳入压缩阈值判断：system 也占用上下文窗口，前端展示口径含 system 段，后端判断需一致
		tokens += systemTokens;
		ContextWindowInfo window = contextWindow(model);
		if (tokens <= window.autoCompactThreshold()) {
			return Optional.empty();
		}
		// Layer 3 兜底：超过硬上限时强制全部进 head 摘要，recent 为空
		boolean isHardLimit = tokens > window.hardLimitThreshold();
		SelectResult selected = isHardLimit ? new SelectResult(boundary.uncompressed(), List.of())
				: select(boundary.uncompressed(), model, pushReasoning);
		// head 为空仅当 uncompressed 为空（纯 previousSummary 超阈值且无新内容可摘要），
		// 此时重新摘要无意义，跳过压缩；在触发 onStarted 之前返回，避免推送 CompactionStarted
		// 后又无 CompactionEnded 导致事件流不闭合
		if (selected.head().isEmpty()) {
			return Optional.empty();
		}
		// 确认需要压缩，触发 onStarted（推送 CompactionStarted）后再调 LLM 压缩
		if (onStarted != null) {
			onStarted.run();
		}
		return Optional.of(doCompact(boundary, selected, reason, isHardLimit, model, pushReasoning));
	}

	@Override
	public CompactionResult compact(List<ChatContextMessage> messages, CompactionReason reason, ModelSelector model) {
		// 手动压缩路径绕过阈值判断，isHardLimit=false（不走 Layer 3 兜底，按正常分层切分）
		CompactionBoundary boundary = resolveBoundary(messages);
		boolean pushReasoning = pushReasoningToLlm(model);
		SelectResult selected = select(boundary.uncompressed(), model, pushReasoning);
		return doCompact(boundary, selected, reason, false, model, pushReasoning);
	}

	@Override
	public Set<String> microcompact(List<ChatContextMessage> messages) {
		ChatSettings.Compaction config = compactionConfig();
		// 总开关：关闭时不对任何 tool 输出做规则裁剪（Layer 1 微压缩整体停用）
		if (!Boolean.TRUE.equals(config.pruneEnabled())) {
			return Set.of();
		}
		int keepRecent = config.microcompactKeepRecent();
		long protectTokens = config.pruneProtectTokens();
		long minTokens = config.pruneMinimumTokens();
		Set<String> whitelist = Set.copyOf(config.microcompactToolWhitelist());

		// 找最后一条 COMPACTION 消息索引（仅处理本次压缩后的近端 tool 段）
		int lastCompactionIdx = findLastCompactionIndex(messages);

		// 从 COMPACTION 之后收集所有白名单内、未清理、未被 Layer 0 预算裁剪的 tool 消息（旧→新）
		// budgetReplacedAt != null 表示为当前 turn 聚合预算裁剪的处理结果（可 Read 恢复），
		// 与 Layer 1 的不可恢复清理（clearedAt）互斥，跳过避免重复处理。
		List<ChatContextMessage> toolMsgs = new ArrayList<>();
		for (int i = lastCompactionIdx + 1; i < messages.size(); i++) {
			ChatContextMessage msg = messages.get(i);
			if (msg.role() == ChatMessageRole.TOOL && msg.clearedAt() == null && msg.budgetReplacedAt() == null
					&& isWhitelistedTool(msg, whitelist)) {
				toolMsgs.add(msg);
			}
		}

		// 触发条件（AND）：数量超 keepRecent 且候选段累计 token 超保护阈值且可清理量超最小触发量才裁剪。
		// 纯数量驱动会裁剪掉小输出（如 Glob 几行结果），叠加 token 保护条件避免无谓裁剪仍有价值的内容。
		if (toolMsgs.size() <= keepRecent) {
			return Set.of();
		}
		long toolTokens = toolMsgs.stream()
			.mapToLong(m -> TokenEstimator.INSTANCE.estimate(m.tokenSourceText(false)))
			.sum();
		// prune 保护门槛：候选段累计 token 未超保护阈值时不进入裁剪（避免小段无谓裁剪）
		if (toolTokens <= protectTokens) {
			return Set.of();
		}

		// 保留最近 keepRecent 条，其余标记清理；同时累计待裁剪 token 供执行门槛判断
		Set<String> toClear = new HashSet<>(toolMsgs.size() - keepRecent);
		long toClearTokens = 0;
		for (int i = 0; i < toolMsgs.size() - keepRecent; i++) {
			ChatContextMessage m = toolMsgs.get(i);
			toClear.add(m.messageId());
			toClearTokens += TokenEstimator.INSTANCE.estimate(m.tokenSourceText(false));
		}
		// prune 执行门槛：待裁剪累计 token 未超最小触发量时不实际标记清理
		if (toClearTokens < minTokens) {
			return Set.of();
		}
		return toClear;
	}

	@Override
	public ContextCompactor.ToolResultBudgetResult applyToolResultBudget(List<ChatContextMessage> messages, Path cwd,
			SessionId sessionId) {
		ChatSettings.Compaction config = compactionConfig();
		// 总开关：关闭时不对任何 tool 输出做预算裁剪（Layer 0 与 Layer 1 微压缩一同停用）
		if (!Boolean.TRUE.equals(config.pruneEnabled())) {
			return new ContextCompactor.ToolResultBudgetResult(Map.of(), Set.of());
		}
		long budgetTokens = config.perTurnBudgetTokens();
		int previewChars = config.budgetPreviewChars();

		// 找最后一条 USER 消息索引（当前 turn 起点）；无 USER 消息时从头扫描
		int turnStart = messages.size();
		for (int i = messages.size() - 1; i >= 0; i--) {
			if (messages.get(i).role() == ChatMessageRole.USER) {
				turnStart = i;
				break;
			}
		}

		// 收集当前 turn 内 fresh tool 消息（budgetSeenAt==null && clearedAt==null），记录单个结果 token
		// 数。
		// budgetSeenAt 为 Layer 0 定稿冻结标记（seenIds）：已定稿的结果（无论是否被裁剪）不再进入预算裁剪，
		// 避免已发送过的结果被二次改写破坏前缀缓存（对齐 Claude Code ContentReplacementState.seenIds）。
		List<ChatContextMessage> freshTools = new ArrayList<>();
		for (int i = turnStart; i < messages.size(); i++) {
			ChatContextMessage msg = messages.get(i);
			if (msg.role() == ChatMessageRole.TOOL && msg.budgetSeenAt() == null && msg.clearedAt() == null) {
				freshTools.add(msg);
			}
		}
		if (freshTools.isEmpty()) {
			return new ContextCompactor.ToolResultBudgetResult(Map.of(), Set.of());
		}

		// 本次扫描的所有 fresh 结果无论是否被裁剪都定稿（seenIds 冻结），返回给调用方标记 budgetSeenAt
		Set<String> frozen = new HashSet<>(freshTools.size());
		for (ChatContextMessage m : freshTools) {
			frozen.add(m.messageId());
		}

		// 计算聚合 token 数；未超预算无需裁剪（但所有 fresh 仍已定稿）
		long totalTokens = freshTools.stream().mapToLong(this::toolResultTokens).sum();
		if (totalTokens <= budgetTokens) {
			return new ContextCompactor.ToolResultBudgetResult(Map.of(), frozen);
		}

		// 按单条结果 token 数降序排序，优先落盘最大的（用最少的裁剪条数达成预算，保留更多完整结果）。
		// 对齐 Claude Code selectFreshToReplace。fresh 均为未定稿结果（seenIds 冻结保证已发送过的不在此列），
		// 从大到小不会造成已建缓存前缀被改写。
		freshTools.sort(Comparator.comparingLong((ChatContextMessage m) -> toolResultTokens(m)).reversed());

		Map<String, String> callIdToPreview = new HashMap<>();
		long remaining = totalTokens;
		for (ChatContextMessage msg : freshTools) {
			// 已降到预算内，停止裁剪
			if (remaining <= budgetTokens) {
				break;
			}
			String fullText = toolResultText(msg);
			if (fullText.isEmpty()) {
				continue;
			}
			// 完整内容放 jsonl外面。tool 消息的 messageId 即 callId（见 appendToolResponse），
			// 与 bound 外置文件名一致，同一工具结果天然幂等（不重复生成文件）。
			String preview = toolOutputStore.persistAndPreview(fullText, previewChars, cwd, sessionId, msg.messageId());
			callIdToPreview.put(msg.messageId(), preview);
			// 落盘后该条从聚合 token 中扣除（用 preview 的 token 近似替代完整结果 token，保证后续预算判断贴近真实）
			remaining -= (toolResultTokens(msg) - TokenEstimator.INSTANCE.estimate(preview));
		}
		return new ContextCompactor.ToolResultBudgetResult(callIdToPreview, frozen);
	}

	/**
	 * tool 消息的 responseData 聚合 token 数（tool 消息 text 固定为空串，内容在 toolResponses）。
	 */
	private long toolResultTokens(ChatContextMessage msg) {
		return TokenEstimator.INSTANCE.estimate(toolResultText(msg));
	}

	/**
	 * 拼接 tool 消息所有 toolResponses 的 responseData 为完整文本（供落盘与 token 统计）。
	 */
	private String toolResultText(ChatContextMessage msg) {
		if (msg.toolResponses() == null || msg.toolResponses().isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (ChatContextMessage.ToolResponseRef ref : msg.toolResponses()) {
			sb.append(ref.responseData());
		}
		return sb.toString();
	}

	@Override
	public boolean isOverflow(List<ChatContextMessage> messages, ModelSelector model) {
		CompactionBoundary boundary = resolveBoundary(messages);
		boolean pushReasoning = pushReasoningToLlm(model);
		long tokens = TokenEstimator.INSTANCE.estimate(boundary.previousSummary());
		for (ChatContextMessage msg : boundary.uncompressed()) {
			tokens += TokenEstimator.INSTANCE.estimate(msg.tokenSourceText(pushReasoning));
		}
		return tokens > contextWindow(model).hardLimitThreshold();
	}

	/** select 切分结果：head=待压缩段，tail=近端保留段。 */
	private record SelectResult(List<ChatContextMessage> head, List<ChatContextMessage> tail) {
	}

	/** 对话 turn 边界（从一条 USER 消息到下一条 USER 消息之前）。 */
	private record Turn(int start, int end) {
	}

	/**
	 * 压缩执行（手动 compact 与自动 compactIfNeeded 共用）。
	 * @param boundary 已解析的压缩边界（复用，避免重复遍历）
	 * @param selected 已切分好的 head/tail（由调用方通过 select 或 Layer 3 兜底构造）
	 * @param reason 压缩原因
	 * @param isHardLimit 是否走 Layer 3 兜底（仅用于日志，select 逻辑已在调用方处理）
	 * @param model 主聊天模型选择器，透传给压缩 LLM 调用（agent.model 优先，未配时回退到此模型）
	 * @param pushReasoning 推理回传 gate（recent 段 token 计量口径，与切分/阈值判断一致）
	 */
	private CompactionResult doCompact(CompactionBoundary boundary, SelectResult selected, CompactionReason reason,
			boolean isHardLimit, ModelSelector model, boolean pushReasoning) {
		List<ChatContextMessage> toCompress = selected.head();
		List<ChatContextMessage> recent = selected.tail();

		// 生成摘要（参考旧摘要）+ 计算 recent tokens
		// 对齐 Claude Code：不对待压缩段做二次截断，直接用原文（或已被 microcompact 替换的占位符）喂给摘要 LLM
		String summary = generateSummary(boundary.previousSummary(), toCompress, model);
		long recentTokens = recent.stream()
			.mapToLong(m -> TokenEstimator.INSTANCE.estimate(m.tokenSourceText(pushReasoning)))
			.sum();

		log.debug(
				"[compaction] 压缩完成: 待压缩={}条, 保留={}条, recentTokens={}, previousSummary={}字符, "
						+ "reason={}, isHardLimit={}",
				toCompress.size(), recent.size(), recentTokens, boundary.previousSummary().length(), reason,
				isHardLimit);

		return new CompactionResult(summary, recent, recentTokens);
	}

	/**
	 * 解析压缩边界：找最后一条 COMPACTION 消息取旧摘要，收集其后的未压缩原文（跳过 SYSTEM 和 COMPACTION）。
	 * <p>
	 * {@link #compact} 和 {@link #compactIfNeeded} 共用此逻辑，避免重复遍历。
	 * </p>
	 */
	private CompactionBoundary resolveBoundary(List<ChatContextMessage> messages) {
		int lastCompactionIdx = findLastCompactionIndex(messages);
		String previousSummary = "";
		if (lastCompactionIdx >= 0) {
			String fullText = messages.get(lastCompactionIdx).text();
			previousSummary = stripCompactionPrefix(fullText);
		}
		List<ChatContextMessage> uncompressed = new ArrayList<>();
		for (int i = lastCompactionIdx + 1; i < messages.size(); i++) {
			ChatContextMessage msg = messages.get(i);
			// 跳过 SYSTEM（system 段由 SystemPromptStore 管理，不参与压缩）和 COMPACTION（边界标记）
			if (msg.role() != ChatMessageRole.SYSTEM && msg.role() != ChatMessageRole.COMPACTION) {
				uncompressed.add(msg);
			}
		}
		return new CompactionBoundary(previousSummary, uncompressed);
	}

	/**
	 * 剥离压缩消息文本前缀（{@link CompactionConstants#COMPACTION_PREFIX}）。
	 * <p>
	 * {@code MessageStore.initializeWithCompaction} /
	 * {@code MessageStore.replaceByCompaction} 写入的 compaction 消息文本 均以
	 * {@link CompactionConstants#COMPACTION_PREFIX} 打头，{@link #resolveBoundary} 取
	 * previousSummary 时剥离本前缀， 避免冗余的「以下是之前对话的历史摘要：\n\n」文本注入 {@code <previous-summary>} 标签。
	 * </p>
	 * <p>
	 * 无前缀时原样返回（兼容历史数据：理论上本项目为绿地项目无历史数据，但 {@code CompactionEnded.text} 来源若未经
	 * {@code MessageStore} 重建可能不带前缀，此处兜底防御性处理）。
	 * </p>
	 */
	private String stripCompactionPrefix(String text) {
		if (text != null && text.startsWith(CompactionConstants.COMPACTION_PREFIX)) {
			return text.substring(CompactionConstants.COMPACTION_PREFIX.length());
		}
		return text == null ? "" : text;
	}

	/** 压缩边界解析结果（旧摘要 + 未压缩原文） */
	private record CompactionBoundary(String previousSummary, List<ChatContextMessage> uncompressed) {
	}

	/**
	 * 找最后一条 COMPACTION 角色消息的索引。
	 * @return 索引，-1 表示无压缩消息
	 */
	private int findLastCompactionIndex(List<ChatContextMessage> messages) {
		for (int i = messages.size() - 1; i >= 0; i--) {
			if (messages.get(i).role() == ChatMessageRole.COMPACTION) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * token 预算式切分（对齐 opencode select）：按 tailTurns + preserveRecentTokens 将未压缩消息切分为
	 * head（待压缩）和 tail（近端保留）。
	 * <p>
	 * 算法步骤：
	 * </p>
	 * <ol>
	 * <li>按 USER 消息切分为 turn 列表，取最近 {@code tailTurns} 个 turn 作为近端候选</li>
	 * <li>从后往前累计各 turn 的 token，未超 budget 则保留整个 turn 到 tail</li>
	 * <li>超 budget 的 turn 用 {@link #splitTurn} 细分：在 turn 内找让 tail 部分不超过剩余 budget
	 * 的切分点</li>
	 * <li>keepStart==null（无法切分）→ head=全部、tail=空（全量摘要兜底）</li>
	 * <li>keepStart==0（所有 recent turns 都在 budget 内）→ head=全部、tail=空（全量重摘要收敛膨胀摘要）</li>
	 * </ol>
	 * <p>
	 * <b>keepStart==0 语义</b>：所有 recent turns 累加 token ≤ budget，表示未压缩段全部可放进近端预算。
	 * 此时触发压缩的根源是 previousSummary 膨胀（多次压缩累积）而非未压缩段过大，对齐 opencode select：
	 * head=全部未压缩消息重新摘要（以旧摘要为锚收敛），避免 previousSummary 反复膨胀时每轮超阈值又每轮空转， 直到硬上限才被 Layer 3 救回。
	 * </p>
	 * @param messages 未压缩的对话消息（COMPACTION 之后的原文，已跳过 SYSTEM）
	 * @param model 当前模型选择器，用于计算 effectiveWindow 和预算自适应
	 * @param pushReasoning 推理回传 gate（token 预算切分口径，与阈值判断一致）
	 * @return head=待压缩段，tail=近端保留段
	 */
	private SelectResult select(List<ChatContextMessage> messages, ModelSelector model, boolean pushReasoning) {
		if (messages.isEmpty()) {
			return new SelectResult(messages, List.of());
		}
		ContextWindowInfo window = contextWindow(model);
		int limit = window.tailTurns();
		if (limit <= 0) {
			// 全部进 head 摘要
			return new SelectResult(messages, List.of());
		}
		long budget = window.preserveRecentTokens();

		List<Turn> all = turns(messages);
		if (all.isEmpty()) {
			// 无 USER 消息 → 全部进 head 摘要
			return new SelectResult(messages, List.of());
		}

		// 取最近 limit 个 turn
		int fromIdx = Math.max(0, all.size() - limit);
		List<Turn> recent = all.subList(fromIdx, all.size());

		// 预计算每个 recent turn 的 token 大小
		long[] sizes = new long[recent.size()];
		for (int i = 0; i < recent.size(); i++) {
			Turn turn = recent.get(i);
			long size = 0;
			for (int j = turn.start(); j < turn.end(); j++) {
				size += TokenEstimator.INSTANCE.estimate(messages.get(j).tokenSourceText(pushReasoning));
			}
			sizes[i] = size;
		}

		// 从后往前累计，找 keep 起点
		long total = 0;
		Integer keepStart = null;
		for (int i = recent.size() - 1; i >= 0; i--) {
			Turn turn = recent.get(i);
			long size = sizes[i];
			if (total + size <= budget) {
				total += size;
				keepStart = turn.start();
				continue;
			}
			// 当前 turn 超预算，尝试 splitTurn 细分
			long remaining = budget - total;
			Optional<Integer> split = splitTurn(messages, turn, remaining, pushReasoning);
			if (split.isPresent()) {
				keepStart = split.get();
			}
			// 无论 split 是否成功，都 break（不再继续往前累计）
			break;
		}

		// keepStart==null（无法切分，splitTurn 失败且无 turn 在 budget 内）→ 全部进 head 摘要
		if (keepStart == null) {
			return new SelectResult(messages, List.of());
		}
		// keepStart==0（最近 tailTurns 个 turn 全部在 budget 内）→ 对齐 opencode select：head=全部重新摘要，
		// 连同 previousSummary 锚定收敛膨胀的旧摘要，避免 previousSummary 反复膨胀时每轮空转到硬上限才被救回
		if (keepStart == 0) {
			return new SelectResult(messages, List.of());
		}
		return new SelectResult(messages.subList(0, keepStart), messages.subList(keepStart, messages.size()));
	}

	/**
	 * 按 USER 消息切分 turn 列表（对齐 opencode turns）。
	 * <p>
	 * 每个 turn 从一条 USER 消息开始，到下一条 USER 消息之前结束（最后一条 USER 到末尾）。 COMPACTION 消息已在
	 * {@code resolveBoundary} 时过滤，此方法输入均为未压缩原文。
	 * </p>
	 */
	private List<Turn> turns(List<ChatContextMessage> messages) {
		List<Turn> result = new ArrayList<>();
		int prevStart = -1;
		for (int i = 0; i < messages.size(); i++) {
			if (messages.get(i).role() != ChatMessageRole.USER) {
				continue;
			}
			if (prevStart >= 0) {
				// 前一个 turn 的 end = 当前 USER 消息索引
				result.add(new Turn(prevStart, i));
			}
			prevStart = i;
		}
		if (prevStart >= 0) {
			// 最后一个 turn 的 end = messages 末尾
			result.add(new Turn(prevStart, messages.size()));
		}
		return result;
	}

	/**
	 * 单个 turn 内部的安全切分（对齐 opencode splitTurn）。
	 * <p>
	 * 从 {@code turn.start+1} 正序扫描，找第一个让 {@code messages[start..turn.end)} 的 token ≤
	 * budget 的起点。 <b>只在 USER/ASSISTANT 边界切分</b>，跳过 TOOL 消息，避免破坏 tool call 配对 （TOOL
	 * 消息必须跟随其发起的 ASSISTANT 消息，分离会导致 LLM 收到孤立的 tool 响应）。
	 * </p>
	 * <p>
	 * ponytail 天花板：suffixSum 预计算为 O(n)，扫描 O(n)，总体 O(n)。turn 内消息数通常 &lt;50，无性能瓶颈。
	 * </p>
	 * @param messages 完整消息列表
	 * @param turn 当前待细分的 turn
	 * @param budget 剩余 token 预算（tail 部分允许的最大 token）
	 * @param pushReasoning 推理回传 gate（token 预算切分口径，与阈值判断一致）
	 * @return 切分起点索引（messages[start..turn.end) 为 tail），empty 表示无法安全切分
	 */
	private Optional<Integer> splitTurn(List<ChatContextMessage> messages, Turn turn, long budget,
			boolean pushReasoning) {
		if (budget <= 0 || turn.end() - turn.start() <= 1) {
			return Optional.empty();
		}
		// 预计算后缀 token 和：suffixSum[i-start] = sum(messages[i..turn.end))
		int len = turn.end() - turn.start();
		long[] suffixSum = new long[len];
		long acc = 0;
		for (int i = turn.end() - 1; i >= turn.start(); i--) {
			acc += TokenEstimator.INSTANCE.estimate(messages.get(i).tokenSourceText(pushReasoning));
			suffixSum[i - turn.start()] = acc;
		}
		// 正序扫描，找第一个让 tail token <= budget 的安全切分点
		for (int start = turn.start() + 1; start < turn.end(); start++) {
			ChatMessageRole role = messages.get(start).role();
			if (role != ChatMessageRole.USER && role != ChatMessageRole.ASSISTANT) {
				// 跳过 TOOL 消息，避免破坏 tool call 配对
				continue;
			}
			if (suffixSum[start - turn.start()] <= budget) {
				return Optional.of(start);
			}
		}
		return Optional.empty();
	}

	/**
	 * 调用 LLM 生成摘要，参考旧摘要，阻塞聚合完整文本。
	 * <p>
	 * LLM 调用委托 {@link HiddenAgentExecutor#execute}：agent 解析（compaction agent
	 * 未注册时快速失败抛异常）、 模型解析、流式聚合均在其中完成。 本方法仅负责压缩特定的 userPrompt 文本组装。
	 * </p>
	 * <p>
	 * <b>previous-summary 标签注入</b>：有旧摘要时用 {@code <previous-summary>} XML 标签锚定旧摘要文本， 提示
	 * LLM 「更新而非重写」——保留仍成立的细节、移除过时的细节、合并新增的事实。 对齐 opencode 的 summary 锚定语义， 防止 LLM
	 * 误把旧摘要当作"对话历史"重复纳入摘要。
	 * </p>
	 * @param previousSummary 旧摘要文本（可为空）
	 * @param toCompress 待压缩的消息列表
	 * @param model 主聊天模型选择器，透传给 hiddenAgentExecutor（agent.model 优先，未配时回退到此模型）
	 * @return 完整摘要文本
	 */
	private String generateSummary(String previousSummary, List<ChatContextMessage> toCompress, ModelSelector model) {
		if (toCompress.isEmpty()) {
			return "";
		}

		int toolOutputMaxChars = compactionConfig().summaryToolOutputMaxChars();

		StringBuilder sessionText = new StringBuilder();
		if (previousSummary != null && !previousSummary.isBlank()) {
			// previous-summary 标签注入：要求 LLM 更新而非重写
			// 保留仍成立的细节，移除过时的细节，合并新增的事实
			sessionText.append("更新以下锚定摘要，使用上方的对话历史。\n")
				.append("保留仍成立的细节，移除过时的细节，合并新增的事实。\n\n")
				.append("<previous-summary>\n")
				.append(previousSummary)
				.append("\n</previous-summary>\n\n")
				.append("【对话内容】\n");
		}
		else {
			sessionText.append("从以下对话历史生成初始摘要。\n\n【对话内容】\n");
		}
		for (ChatContextMessage msg : toCompress) {
			// 摘要专用投影：把工具调用/工具响应的完整 JSON 精简为「工具名 + 关键参数 + 截断后的结果」，
			// 避免几百条工具 JSON 噪音污染摘要（对齐 opencode serialize + TOOL_OUTPUT_MAX_CHARS 机制）。
			sessionText.append(summarizableText(msg, toolOutputMaxChars)).append("\n\n");
		}

		// 委托 HiddenAgentExecutor 执行单次 LLM 调用：mainModel 传主模型（agent.model 优先，未配时回退到主模型）
		return hiddenAgentExecutor.execute(BuiltinAgentId.COMPACTION.code(), sessionText.toString(), model);
	}

	/**
	 * 摘要专用投影：把单条消息转换为摘要 LLM 友好的紧凑文本。
	 * <p>
	 * 与发送给主 LLM 的 {@link ChatContextMessage#tokenSourceText()}
	 * 不同，这里目标是<b>提炼关键事实、剔除噪音</b>：
	 * <ul>
	 * <li>USER：原文 + 图片附件占位</li>
	 * <li>ASSISTANT：文本 + 推理内容（reasoning）+ 工具调用只保留「工具名(关键参数)」，不拼接完整 JSON</li>
	 * <li>TOOL：工具名 + 截断后的结果（超 {@code toolOutputMaxChars} 加截断标记）；已被清理/预算裁剪的用占位符</li>
	 * <li>SYSTEM / COMPACTION：原文</li>
	 * </ul>
	 * 此投影不影响 ChatContext 数据本身，与 Layer 0（预算裁剪）/ Layer 1（微压缩）互不干扰。
	 * </p>
	 * @param msg 待投影的消息
	 * @param toolOutputMaxChars 单条工具结果允许的最大字符数
	 * @return 投影后的紧凑文本
	 */
	private String summarizableText(ChatContextMessage msg, int toolOutputMaxChars) {
		return switch (msg.role()) {
			case USER -> {
				String mediaDesc = msg.media().isEmpty() ? "" : "（附 " + msg.media().size() + " 张图片）";
				yield "[user] " + msg.text() + mediaDesc;
			}
			case ASSISTANT -> {
				// 对齐 opencode serialize：工具调用完整保留 name(完整 JSON 参数)，仅做字符截断，
				// 不精简参数——避免丢失 file_path/url/command 等关键字段上下文。
				// 噪音控制交给 compaction prompt（忽略原始 JSON、提炼精确路径/符号/命令）。
				// reasoning 投影：决策依据（为何选此方案/排除什么）是高价值上下文，
				// 对齐 opencode serialize 的 [Assistant reasoning] 标注，仅做字符截断。
				StringBuilder sb = new StringBuilder("[assistant] ");
				if (msg.text() != null && !msg.text().isBlank()) {
					sb.append(msg.text());
				}
				if (msg.reasoning() != null && !msg.reasoning().isBlank()) {
					sb.append("\n  [reasoning] ").append(truncateForSummary(msg.reasoning(), toolOutputMaxChars));
				}
				if (msg.toolCalls() != null) {
					for (ChatContextMessage.ToolCallRef call : msg.toolCalls()) {
						sb.append("\n  [tool call] ")
							.append(call.name())
							.append("(")
							.append(truncateForSummary(call.arguments(), toolOutputMaxChars))
							.append(')');
					}
				}
				yield sb.toString();
			}
			case TOOL -> {
				if (msg.clearedAt() != null) {
					yield "[tool result] " + toolResponseNames(msg) + " [已清理的旧工具结果]";
				}
				StringBuilder sb = new StringBuilder("[tool result] ");
				if (msg.toolResponses() != null && !msg.toolResponses().isEmpty()) {
					ChatContextMessage.ToolResponseRef resp = msg.toolResponses().get(0);
					sb.append(resp.name()).append(": ");
					sb.append(truncateForSummary(toolResultText(msg), toolOutputMaxChars));
				}
				yield sb.toString();
			}
			case SYSTEM, COMPACTION -> msg.text();
		};
	}

	/**
	 * 摘要投影用截断：超长时保留头部并加截断标记（对齐 opencode truncateToolOutput）。
	 */
	private String truncateForSummary(String text, int maxChars) {
		if (text == null || text.length() <= maxChars) {
			return text;
		}
		return text.substring(0, maxChars) + "\n[工具结果已截断，省略 " + (text.length() - maxChars) + " 字符]";
	}

	/**
	 * 拼接 tool 消息中所有工具名（逗号分隔），供摘要投影中「已清理的旧工具结果」标记使用。
	 */
	private String toolResponseNames(ChatContextMessage msg) {
		if (msg.toolResponses() == null || msg.toolResponses().isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (ChatContextMessage.ToolResponseRef ref : msg.toolResponses()) {
			if (sb.length() > 0) {
				sb.append(", ");
			}
			sb.append(ref.name());
		}
		return sb.toString();
	}

	/**
	 * 判断 tool 消息的工具名是否在白名单内。
	 * <p>
	 * tool 消息通过 {@link ChatContextMessage#toolResponses()} 携带工具名（ToolResponseRef.name），
	 * 只要任一响应的工具名在白名单内即视为白名单 tool 消息。
	 * </p>
	 */
	private boolean isWhitelistedTool(ChatContextMessage msg, Set<String> whitelist) {
		if (msg.toolResponses() == null || msg.toolResponses().isEmpty()) {
			return false;
		}
		for (ChatContextMessage.ToolResponseRef ref : msg.toolResponses()) {
			if (whitelist.contains(ref.name())) {
				return true;
			}
		}
		return false;
	}

}
