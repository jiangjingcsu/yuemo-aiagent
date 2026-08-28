package com.yuemo.ai.chat.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.application.query.SessionProjector;
import com.yuemo.ai.chat.application.util.LlmJsonExtractor;
import com.yuemo.ai.chat.domain.enums.BuiltinAgentId;
import com.yuemo.ai.chat.domain.enums.ChatMessageRole;
import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryPromptFilters;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.message.AssistantMessage;
import com.yuemo.ai.chat.domain.model.session.message.AssistantText;
import com.yuemo.ai.chat.domain.model.session.message.CompactionMessage;
import com.yuemo.ai.chat.domain.model.session.message.SessionMessage;
import com.yuemo.ai.chat.domain.model.session.message.UserMessage;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.executor.HiddenAgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveRequest;
import com.yuemo.ai.chat.domain.port.store.EventStore;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 记忆提取协调器 —— 在回合结束后异步触发记忆提取（LLM 蒸馏）。
 * <p>
 * 职责：从本回合的「最近对话摘录」（用户消息与助手回复的往返）中提取值得长期保留的事实（用户偏好、项目决策、踩坑教训、
 * 业务规则等），自动沉淀为对应类型的记忆。与压缩钩子（MemoryCompactionHook）互补：压缩钩子在压缩时将摘要保存为
 * SESSION_SUMMARY；本协调器主动提取洞察。
 * </p>
 * <p>
 * <b>提取时机</b>：对齐 Mem0 的「消息对提取」——在回合正常结束（LLM 已产出回复）后异步执行，此时 {@code ChatContextMessage}
 * 含完整往返（含助手回复），可消解指代、沉淀助手侧信息；不阻塞主聊天流。
 * </p>
 * <p>
 * <b>查重参照</b>：对齐 Mem0 context lookup——用向量检索与当前摘录语义相似的 top 记忆（而非全量清单）作为去重参照， 控制每次提取的 token
 * 成本并提升去重信号。
 * </p>
 * <p>
 * <b>降级策略</b>：LLM 蒸馏不可用或输出无法解析时<b>直接跳过</b>（不新增故障面）。历史上曾用关键词启发式把未蒸馏的
 * 原文整段存为记忆，污染常驻注入索引，现移除（与会话结束蒸馏路径的跳过语义保持一致）。
 * </p>
 * <p>
 * <b>fire-and-forget</b>：提取在虚拟线程池异步执行，即使 embedding/LLM 不可用也不影响主聊天流程。
 * </p>
 * <p>
 * 产物长度上限（{@code maxExtractLength}）从 {@link BusinessConfigPort} 合并后的 memory 段读取（yml 默认
 * 500）， <b>PATCH 后即时生效</b>。
 * </p>
 */
@Component
@Slf4j
public class MemoryExtractionCoordinator implements DisposableBean {

	private final MemoryOperations memoryOps;

	private final BusinessConfigPort configPort;

	private final HiddenAgentExecutor hiddenAgentExecutor;

	private final ObjectMapper objectMapper;

	/** 会话结束蒸馏时喂给 LLM 的对话记录上限（字符，取最近片段），遏制超长会话的 token 开销 */
	private static final int TRANSCRIPT_MAX_CHARS = 20_000;

	private static final String SESSION_LABEL = "会话对话记录（会话结束，请提炼出跨会话仍可复用的洞察）";

	/** 提取参照的最近消息条数（不足则取全部）——对齐 Mem0 预取最近历史做指代消解 */
	private static final int EXCERPT_MESSAGE_TAIL = 10;

	/** 提取摘录文本截断上限（字符，取最近片段；本端提取上下文远小于会话结束蒸馏） */
	private static final int EXCERPT_MAX_CHARS = 8_000;

	/** 摘录中「摘要:」行的截断上限（字符）——压缩摘要可能很长，只保留前缀作为指代消解上下文，防止 LLM 照抄摘要段落 */
	private static final int COMPACTION_EXCERPT_MAX_CHARS = 400;

	/** 摘录摘要行截断标记 */
	private static final String EXCERPT_TRUNCATE_SUFFIX = "……（摘要截断，勿照抄）";

	/** 会话事件流端口 —— 从 jsonl 事件流重建会话消息以支持「会话结束蒸馏」 */
	private final EventStore eventStore;

	/** 额外日志端口：与主日志隔离的异步审计日志（记录 parseFacts 等报错现场） */
	private final ExtraLogPort extraLogPort;

	private final ExecutorService executor = Executors
		.newThreadPerTaskExecutor(Thread.ofVirtual().name("memory-extract-", 0).factory());

	public MemoryExtractionCoordinator(MemoryOperations memoryOps, BusinessConfigPort configPort,
			HiddenAgentExecutor hiddenAgentExecutor, ObjectMapper objectMapper, EventStore eventStore,
			ExtraLogPort extraLogPort) {
		this.memoryOps = memoryOps;
		this.configPort = configPort;
		this.hiddenAgentExecutor = hiddenAgentExecutor;
		this.objectMapper = objectMapper;
		this.eventStore = eventStore;
		this.extraLogPort = extraLogPort;
	}

	/**
	 * 回合结束时提取并保存记忆（异步 fire-and-forget）。
	 * <p>
	 * 输入为最近 {@code EXCERPT_MESSAGE_TAIL} 条对话消息（含助手回复），供 LLM 做带语境的提取（指代消解 + 助手侧信息沉淀）。
	 * </p>
	 * @param userInput 本回合的用户输入（用于 trivial 过滤）
	 * @param messages 本回合 LLM 视图消息（含助手回复；取最近尾部，可为全量历史）
	 * @param workspaceId 当前工作区 ID（记忆作用域键）
	 * @param sessionId 当前会话 ID
	 * @param mainModel 主聊天模型选择器（供 hidden agent 解析模型）
	 */
	public void extractFromTurn(String userInput, List<ChatContextMessage> messages, WorkspaceId workspaceId,
			SessionId sessionId, ModelSelector mainModel) {
		if (userInput == null || userInput.isBlank() || MemoryPromptFilters.isTrivial(userInput)) {
			return;
		}
		executor.submit(() -> doExtract(userInput, messages, workspaceId, sessionId, mainModel));
	}

	/** 实际提取逻辑（在虚拟线程池中执行） */
	private void doExtract(String userInput, List<ChatContextMessage> messages, WorkspaceId workspaceId,
			SessionId sessionId, ModelSelector mainModel) {
		try {
			String excerpt = buildTurnExcerpt(messages);
			if (excerpt.isBlank()) {
				log.debug("[MEMORY] 回合摘录为空，跳过提取");
				return;
			}

			List<MemoryFact> facts;
			try {
				facts = distill("【最近对话摘录】\n" + excerpt, userInput, workspaceId, mainModel);
			}
			catch (Exception llmEx) {
				// LLM 蒸馏不可用：跳过（不新增故障面）
				log.warn("[MEMORY] LLM 蒸馏提取不可用，跳过: {}", llmEx.getMessage());
				return;
			}

			if (facts == null) {
				// 输出无法解析：跳过（不新增故障面）
				log.warn("[MEMORY] LLM 提取输出无法解析，跳过");
				return;
			}
			if (facts.isEmpty()) {
				log.debug("[MEMORY] LLM 提取无值得保留的事实");
				return;
			}

			int maxExtractLength = configPort.current().memory().maxExtractLength();
			int saved = saveFacts(facts, workspaceId, sessionId, maxExtractLength);
			if (saved > 0) {
				log.info("[MEMORY] LLM 提取保存 {} 条记忆", saved);
			}
		}
		catch (Exception e) {
			log.warn("[MEMORY] 自动提取失败: error={}", e.getMessage());
		}
	}

	/**
	 * 从最近对话消息构建提取摘录文本（过滤系统/工具消息，仅保留用户/助手/压缩摘要；截断到 {@code EXCERPT_MAX_CHARS}）。
	 * <p>
	 * 取最近片段承载「最新对话」，提取价值最高，且与索引注入的「只跟随最新事实演进」语义自洽。 纯函数静态方法，便于单元自检。
	 * </p>
	 */
	static String buildTurnExcerpt(List<ChatContextMessage> messages) {
		if (messages == null || messages.isEmpty()) {
			return "";
		}
		int from = Math.max(0, messages.size() - EXCERPT_MESSAGE_TAIL);
		StringBuilder text = new StringBuilder();
		for (int i = from; i < messages.size(); i++) {
			ChatContextMessage msg = messages.get(i);
			String piece = toExcerptLine(msg);
			if (piece != null) {
				text.append(piece).append('\n');
			}
		}
		String full = text.toString().strip();
		return full.length() > EXCERPT_MAX_CHARS ? full.substring(full.length() - EXCERPT_MAX_CHARS) : full;
	}

	/**
	 * 将一条对话消息转为摘录行；无法承载对话语义（系统/工具）返回 null。
	 * <p>
	 * 压缩摘要（COMPACTION）行经 {@link #truncateAbstract} 瘦身后参与摘录：保留前缀作指代消解上下文， 同时防止大段摘要「照抄式」被
	 * LLM 提取为记忆（与 memory-extractor 提示词「不要照抄摘要」协同）。
	 * </p>
	 */
	static String toExcerptLine(ChatContextMessage msg) {
		// 仅保留承载对话语义的角色；SYSTEM/TOOL 消息不含可提取事实，跳过
		if (msg.role() == ChatMessageRole.USER && msg.text() != null && !msg.text().isBlank()) {
			return "用户: " + msg.text();
		}
		if (msg.role() == ChatMessageRole.ASSISTANT && msg.text() != null && !msg.text().isBlank()) {
			return "助手: " + msg.text();
		}
		if (msg.role() == ChatMessageRole.COMPACTION && msg.text() != null && !msg.text().isBlank()) {
			return "摘要: " + truncateAbstract(msg.text());
		}
		return null;
	}

	/** 摘要行瘦身：超限保留前缀并附截断标记（纯函数便于单测） */
	static String truncateAbstract(String abstractText) {
		if (abstractText.length() <= COMPACTION_EXCERPT_MAX_CHARS) {
			return abstractText;
		}
		return abstractText.substring(0, COMPACTION_EXCERPT_MAX_CHARS) + EXCERPT_TRUNCATE_SUFFIX;
	}

	/**
	 * 会话结束蒸馏（on_session_end）—— 同步截取对话副本后异步提炼为 PROJECT/GLOBAL 记忆。
	 * <p>
	 * 对齐 hermes {@code on_session_end}：在会话被物理删除前调用，用对话历史提炼跨会话可复用的事实。 本方法<b>先同步</b>从 jsonl
	 * 事件流重建对话文本（此时事件流仍存在），再 fire-and-forget 提交 LLM 蒸馏， 不阻塞删除路径。蒸馏目标按类型自然落在 GLOBAL（用户类）或
	 * PROJECT（项目类），使洞察在会话删除后仍被后续会话召回。
	 * </p>
	 * @param sessionId 待结束会话 ID
	 * @param workspaceId 会话所属工作区 ID（PROJECT 作用域记忆绑定对象）
	 */
	public void extractSessionEnd(SessionId sessionId, WorkspaceId workspaceId) {
		if (sessionId == null) {
			return;
		}
		try {
			String transcript = buildTranscript(sessionId);
			if (transcript.isBlank()) {
				log.debug("[MEMORY] 会话结束蒸馏跳过：会话无有效对话内容 sessionId={}", sessionId);
				return;
			}
			executor.submit(() -> doExtractSessionEnd(transcript, workspaceId, sessionId));
		}
		catch (Exception e) {
			log.warn("[MEMORY] 会话结束蒸馏截取失败，跳过: sessionId={} err={}", sessionId, e.getMessage());
		}
	}

	/** 从 jsonl 事件流重建会话的可蒸馏对话文本（用户输入 / 助手正文 / 压缩摘要），无内容返回空串 */
	private String buildTranscript(SessionId sessionId) {
		var envelopes = eventStore.loadAfter(sessionId, 0L);
		if (envelopes == null || envelopes.isEmpty()) {
			return "";
		}
		StringBuilder text = new StringBuilder();
		for (SessionMessage message : new SessionProjector().project(envelopes)) {
			String piece = toText(message);
			if (piece != null) {
				text.append(piece).append('\n');
			}
		}
		String full = text.toString().strip();
		// 取最近片段（上限内），避免超长会话喂爆 LLM
		return full.length() > TRANSCRIPT_MAX_CHARS ? full.substring(full.length() - TRANSCRIPT_MAX_CHARS) : full;
	}

	/** 将一条会话消息转为对话文本；无法承载对话语义的返回 null */
	private String toText(SessionMessage message) {
		if (message instanceof UserMessage um && um.text() != null && !um.text().isBlank()) {
			return "用户: " + um.text();
		}
		if (message instanceof AssistantMessage am) {
			StringBuilder text = new StringBuilder();
			for (var content : am.content()) {
				if (content instanceof AssistantText at && at.text() != null) {
					text.append(at.text()).append('\n');
				}
			}
			return text.length() > 0 ? "助手: " + text.toString().strip() : null;
		}
		if (message instanceof CompactionMessage cm && cm.summary() != null && !cm.summary().isBlank()) {
			return "摘要: " + cm.summary();
		}
		return null;
	}

	/** 实际会话结束蒸馏（在虚拟线程池执行）：LLM 提取并保存，失败跳过不新增故障面 */
	private void doExtractSessionEnd(String transcript, WorkspaceId workspaceId, SessionId sessionId) {
		try {
			List<MemoryFact> facts;
			try {
				facts = distill(SESSION_LABEL + "\n\n" + transcript, transcript, workspaceId, null);
			}
			catch (Exception llmEx) {
				log.warn("[MEMORY] 会话结束 LLM 蒸馏不可用，跳过（不新增故障面）: {}", llmEx.getMessage());
				return;
			}
			if (facts == null || facts.isEmpty()) {
				log.debug("[MEMORY] 会话结束蒸馏无值得保留的跨会话洞察");
				return;
			}
			int maxExtractLength = configPort.current().memory().maxExtractLength();
			int saved = saveFacts(facts, workspaceId, sessionId, maxExtractLength);
			if (saved > 0) {
				log.info("[MEMORY] 会话结束蒸馏保存 {} 条跨会话记忆", saved);
			}
		}
		catch (Exception e) {
			log.warn("[MEMORY] 会话结束蒸馏失败，跳过: {}", e.getMessage());
		}
	}

	/**
	 * 调用 memory-extractor hidden agent 做 LLM 蒸馏。
	 * @param header 喂给 LLM 的对话正文（含消息对或会话记录）
	 * @param dedupQuery 相似记忆检索的查询词（用聚焦的用户输入/会话记录，而非完整正文，控制 embedding 成本并提升去重信号）
	 */
	private List<MemoryFact> distill(String header, String dedupQuery, WorkspaceId workspaceId,
			ModelSelector mainModel) {
		String prompt = header + "\n\n【相似记忆（避免重复提取，向量检索 top 相似，可能为空）】\n"
				+ similarMemoriesSummary(dedupQuery, workspaceId);
		String raw = hiddenAgentExecutor.execute(BuiltinAgentId.MEMORY_EXTRACT.code(), prompt, mainModel);
		return parseFacts(raw);
	}

	/**
	 * 向量检索与当前摘录语义相似的 ACTIVE 记忆作为去重参照（对齐 Mem0 context lookup）。
	 * <p>
	 * 替代历史的「全量 ACTIVE 清单注入」，控制每次提取的 token 成本并提升去重信号；附完整内容（不截断），
	 * 截断会丢失去重所需的边界差异。语义检索偶有遗漏无碍——{@code MemoryOperations#save} 保存时仍做实时向量查重兜底。
	 * </p>
	 */
	private String similarMemoriesSummary(String query, WorkspaceId workspaceId) {
		try {
			List<Memory> similar = memoryOps.searchByKeyword(query, workspaceId, null, List.of(MemoryStatus.ACTIVE), 10,
					0.5);
			if (similar == null || similar.isEmpty()) {
				return "（无）";
			}
			var sb = new StringBuilder();
			for (var m : similar) {
				String c = m.content();
				if (c != null && !c.isBlank()) {
					sb.append("- ").append(c).append('\n');
				}
			}
			return sb.length() == 0 ? "（无）" : sb.toString();
		}
		catch (Exception e) {
			// 查重参照缺失会让 LLM 重复提取，但保存时实时查重仍兜底，此处仅告警不影响主提取
			log.warn("[MEMORY] 相似记忆检索失败，查重参照缺失: {}", e.getMessage());
			return "（检索失败）";
		}
	}

	/**
	 * 解析 LLM 输出的 JSON {@code {"facts":[{content,type,scope,importance}]}}；返回 null 表示无法解析
	 */
	private List<MemoryFact> parseFacts(String raw) {
		if (raw == null || raw.isBlank()) {
			return List.of();
		}
		try {
			JsonNode root = objectMapper.readTree(LlmJsonExtractor.extract(raw));
			JsonNode factsNode = root.path("facts");
			if (!factsNode.isArray()) {
				return null;
			}
			List<MemoryFact> facts = new ArrayList<>();
			for (JsonNode node : factsNode) {
				String content = node.path("content").asText(null);
				if (content == null || content.isBlank()) {
					continue;
				}
				MemoryType type = parseType(node.path("type").asText(null));
				if (type == null || type.isSessionType()) {
					continue;
				}
				MemoryScope scope = parseScope(node.path("scope").asText(null), type);
				Float importance = node.path("importance").isNumber() ? (float) node.path("importance").asDouble()
						: null;
				facts.add(new MemoryFact(content.trim(), type, scope, importance));
			}
			return facts;
		}
		catch (Exception e) {
			// 额外日志：异步记录 LLM 原始输出与报错现场（与主日志隔离，供排障），不阻塞本线程
			extraLogPort.record(MemoryExtractionCoordinator.class, "parseFacts",
					"LLM 提取 JSON 解析失败: error=" + e.getMessage() + ", raw=" + raw);
			log.warn("[MEMORY] LLM 提取 JSON 解析失败: {}", e.getMessage());
			return null;
		}
	}

	/** 保存 LLM 提取到的事实，返回保存条数 */
	private int saveFacts(List<MemoryFact> facts, WorkspaceId workspaceId, SessionId sessionId, int maxExtractLength) {
		int saved = 0;
		for (MemoryFact fact : facts) {
			if (fact.content().length() > maxExtractLength) {
				continue;
			}
			try {
				memoryOps.save(new SaveRequest(fact.content(), fact.type(), fact.scope(), workspaceId, sessionId,
						List.of("auto_extract", "llm_extract", "type_" + fact.type().name()), "LLM_EXTRACTION",
						fact.importance()));
				saved++;
			}
			catch (Exception e) {
				log.warn("[MEMORY] 保存 LLM 提取记忆失败: error={}", e.getMessage());
			}
		}
		return saved;
	}

	/** 解析记忆类型，未知/对话历史类返回 null */
	private MemoryType parseType(String name) {
		if (name == null || name.isBlank()) {
			return null;
		}
		try {
			return MemoryType.valueOf(name.trim().toUpperCase());
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** 解析作用域：默认按类型推断；用户类事实落到 GLOBAL，其余 PROJECT */
	private MemoryScope parseScope(String name, MemoryType type) {
		if (name != null && !name.isBlank()) {
			try {
				return MemoryScope.valueOf(name.trim().toUpperCase());
			}
			catch (IllegalArgumentException ignored) {
				// 非法值落到默认推断
			}
		}
		return inferScope(type);
	}

	/** 根据记忆类型推断作用域：用户类 → GLOBAL；项目知识类 → PROJECT */
	private MemoryScope inferScope(MemoryType type) {
		return switch (type) {
			case USER_PROFILE, USER_PREFERENCE, USER_FEEDBACK -> MemoryScope.GLOBAL;
			default -> MemoryScope.PROJECT;
		};
	}

	/** LLM 提取到的一条事实 */
	private record MemoryFact(String content, MemoryType type, MemoryScope scope, Float importance) {
	}

	@Override
	public void destroy() {
		executor.shutdown();
	}

}