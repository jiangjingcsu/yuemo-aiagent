package com.yuemo.ai.chat.infrastructure.config;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.configuration.AsrConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.CompatibilityChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.McpConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.MemoryStoreConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.ModelConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.TtsConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.WebConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ChatSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.MemoryStoreProbePort;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * 业务配置运行时缓存与合并器（核心 Bean）。
 *
 * <p>
 * 承担三件事：
 * </p>
 * <ol>
 * <li><b>启动时绑定 yml 默认值</b>：通过 {@link org.springframework.boot.context.properties.bind.Binder Binder}
 * 从 {@link Environment} 读取 {@code yuemo.chat}/{@code yuemo.tools}/{@code yuemo.mcp} 三段，作为
 * {@code ymlDefaults} 缓存（不可变）。yml 是「完整默认值」来源，修改需重启后端生效。</li>
 * <li><b>运行时合并</b>：每次 {@link #current()} 返回的 {@link BusinessConfigSnapshot} 为
 * 「yml 默认 + settings.json 覆盖项」的深度合并结果。settings.json 中的字段覆盖 yml 同名字段；
 * settings.json 中缺失的字段使用 yml 默认值。</li>
 * <li><b>model/tts/asr/embedding 段特殊处理</b>：这四段无 yml 默认值，PATCH 后直接发对应副作用事件
 * （model→{@code ModelConfigChangedEvent}，tts→{@code TtsConfigChangedEvent}，
 * asr→{@code AsrConfigChangedEvent}，embedding→{@code EmbeddingConfigChangedEvent}），副作用消费者据此
 * 重建模型实例/切换索引。</li>
 * <li><b>其余段变更通知</b>：{@link #patchSegment(ConfigSegment, Map)} 按段写盘后立即重新合并得到新快照，
 * 按段发布对应副作用事件（chat→{@code ChatConfigChangedEvent}，mcp→{@code McpConfigChangedEvent}，
 * web→{@code WebConfigChangedEvent}），副作用消费者据此执行副作用（如 MCP enabled 变化 → reload）。</li>
 * </ol>
 *
 * <p>
 * <b>实现 {@link ToolConfigPort}</b>：业务消费者原本注入 {@code ToolConfig}（已删除），现统一注入
 * {@code ToolConfigPort}（Spring 自动找到本 Holder 作为唯一实现），通过 {@code current().tools()} 拿到合并后的
 * 工具配置子段。
 * </p>
 *
 * <p>
 * <b>线程安全</b>：{@code ymlDefaults} 与 {@code snapshot} 均为 {@code volatile} 不可变引用，
	 * {@code patchSegment} 整体替换发布。读多写少场景下 volatile 已足够；并发 PATCH 由 {@link ReentrantLock}
	 * 串行化（PATCH 是低频操作，无性能瓶颈）。
 * </p>
 *
 * <p>
 * <b>合并语义</b>：以 ymlDefaults（完整段）为基础，settings.json 覆盖项递归覆盖。 子段为 null 时整段保留 yml
 * 默认；子段非 null 时字段级合并（子段内 null 字段不覆盖，非 null 字段覆盖）。 因此用户在 settings.json 中
 * 可以只写要覆盖的字段，其它字段自动回退到 yml 默认。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["@PostConstruct init"] --> B["Binder 读 yml 四段 → ymlDefaults"]
 *     B --> C["读 settings.json 覆盖项 → ChatSettings"]
 *     C --> D["深度合并 ymlDefaults + overrides"]
 *     D --> E["构造 BusinessConfigSnapshot → volatile snapshot"]
 *     F["patchSegment(segment, patches)"] --> G["ChatSettingsProvider.patchSegmentAndSave 写盘+按段校验"]
 *     G --> H{"segment == MODEL?"}
 *     H -- 是 --> I["发布 ModelConfigChangedEvent"]
 *     H -- 否 --> J["重新读盘 + 合并 → newSnapshot"]
 *     J --> K["比较 previous != newSnapshot"]
 *     K --> L["按段发事件(chat/mcp) + volatile snapshot = newSnapshot"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class BusinessConfigHolder implements ToolConfigPort, BusinessConfigPort {

	private final Environment environment;

	private final ChatSettingsProvider chatSettingsProvider;

	private final ApplicationEventPublisher eventPublisher;

	/** yml 默认值快照（启动时绑定一次，运行期不可变；修改需重启后端） */
	private volatile ChatSettings.ChatSection ymlChat;

	private volatile ChatSettings.ToolsSection ymlTools;

	private volatile ChatSettings.McpSection ymlMcp;

	private volatile ChatSettings.AgentsSection ymlAgents;

	private volatile ChatSettings.MemorySection ymlMemory;

	/** 当前生效的业务配置快照（yml 默认 + settings.json 覆盖项合并结果） */
	private volatile BusinessConfigSnapshot snapshot;

	/**
	 * PATCH 串行化锁：保证写-合并-发布原子性。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本服务运行在虚拟线程池上，{@code synchronized}
	 * 在持锁阻塞时会 pin 虚拟线程到载体线程，{@link ReentrantLock} 不触发 pinning。
	 * </p>
	 */
	private final ReentrantLock patchLock = new ReentrantLock();

	/**
	 * 记忆存储探活器（端口 + 延迟解析）：经 {@link MemoryStoreProbePort} 依赖，{@code ObjectProvider} 按需获取，
	 * 避免与具体实现（{@code MemoryStoreProbe} 依赖本 Holder）的构造器循环依赖。
	 */
	private final ObjectProvider<MemoryStoreProbePort> memoryStoreProbeProvider;

	public BusinessConfigHolder(Environment environment, ChatSettingsProvider chatSettingsProvider,
			ApplicationEventPublisher eventPublisher, ObjectProvider<MemoryStoreProbePort> memoryStoreProbeProvider) {
		this.environment = environment;
		this.chatSettingsProvider = chatSettingsProvider;
		this.eventPublisher = eventPublisher;
		this.memoryStoreProbeProvider = memoryStoreProbeProvider;
	}

	/**
	 * 启动时绑定 yml 默认值 + 合并 settings.json 覆盖项得到初始 snapshot。
	 * <p>
	 * yml 必须完整提供 chat/tools/mcp/agents/memory 五段默认值；任一段缺失即视为配置错误， 立即抛
	 * {@link IllegalStateException} 阻止启动（快速失败）。这样合并后 snapshot 中所有段必非 null， 业务消费者无需做 null
	 * 判断或默认值兜底。
	 * </p>
	 * <p>
	 * 快速失败优于运行时 NPE：错误配置应在启动期暴露，避免运行期偶发 NPE 难以定位。
	 * </p>
	 */
	@PostConstruct
	void init() {
		ymlChat = bindYml("yuemo.chat", ChatSettings.ChatSection.class);
		ymlTools = bindYml("yuemo.tools", ChatSettings.ToolsSection.class);
		ymlMcp = bindYml("yuemo.mcp", ChatSettings.McpSection.class);
		ymlAgents = bindYml("yuemo.agents", ChatSettings.AgentsSection.class);
		ymlMemory = bindYml("yuemo.memory", ChatSettings.MemorySection.class);
		// yml 必须完整提供五段默认值；缺失即配置错误，快速失败阻止启动
		if (ymlChat == null) {
			throw new IllegalStateException("yml 配置错误：yuemo.chat 段缺失，请在 application.yml 中提供完整默认值");
		}
		if (ymlTools == null) {
			throw new IllegalStateException("yml 配置错误：yuemo.tools 段缺失，请在 application.yml 中提供完整默认值");
		}
		if (ymlMcp == null) {
			throw new IllegalStateException("yml 配置错误：yuemo.mcp 段缺失，请在 application.yml 中提供完整默认值");
		}
		if (ymlAgents == null) {
			throw new IllegalStateException("yml 配置错误：yuemo.agents 段缺失，请在 application.yml 中提供完整默认值");
		}
		if (ymlMemory == null) {
			throw new IllegalStateException("yml 配置错误：yuemo.memory 段缺失，请在 application.yml 中提供完整默认值");
		}
		log.info("[CONFIG-HOLDER] yml 默认值绑定完成: chat/tools/mcp/agents/memory 全部就绪");
		this.snapshot = merge();
		log.info("[CONFIG-HOLDER] 初始业务配置快照: {}", snapshot);
	}

	/**
	 * 通过 Spring Binder 从 Environment 读取指定前缀的 yml 配置段并绑定到目标 record。
	 * <p>
	 * 使用 {@link org.springframework.boot.context.properties.bind.Binder#get(Environment)}
	 * 获取 Binder， {@code bindOrCreate} 在 yml 缺失时返回 null（而非抛异常），保证启动健壮性。
	 * </p>
	 */
	private <T> T bindYml(String prefix, Class<T> type) {
		return Binder.get(environment).bind(prefix, type).orElse(null);
	}

	/**
	 * 合并 yml 默认 + settings.json 覆盖项得到当前生效快照。
	 * <p>
	 * 三段分别合并：以 ymlDefault 为基础，settings.json 中的非 null 子段/字段覆盖。 theme 与 trustedWorkspaces
	 * 仅来自 settings.json（无 yml 默认）。
	 * </p>
	 */
	private BusinessConfigSnapshot merge() {
		ChatSettings overrides = chatSettingsProvider.load();
		ChatSettings.ChatSection chat = mergeChat(ymlChat, overrides.chat());
		ChatSettings.ToolsSection tools = mergeTools(ymlTools, overrides.tools());
		ChatSettings.McpSection mcp = mergeMcp(ymlMcp, overrides.mcp());
		ChatSettings.AgentsSection agents = mergeAgents(ymlAgents, overrides.agents());
		ChatSettings.MemorySection memory = mergeMemory(ymlMemory, overrides.memory());
		return new BusinessConfigSnapshot(chat, tools, mcp, agents, memory, overrides.theme(),
				overrides.trustedWorkspaces());
	}

	/**
	 * 合并 chat 段：yml 默认为基础，settings.json 中非 null 子段覆盖，子段内部做字段级合并。
	 * <p>
	 * <b>前置不变量</b>：{@code ymlDefault} 必非 null（由 {@link #init()} 快速失败保证），故无需 null 兜底；
	 * {@code override} 为 null 时直接返回 yml 默认（settings.json 未覆盖该段）。
	 * </p>
	 * <p>
	 * <b>两层合并</b>：
	 * </p>
	 * <ol>
	 * <li><b>子段级</b>：settings.json 中某子段整体为 null 时，保留 yml 默认子段</li>
	 * <li><b>字段级</b>：settings.json 中某子段非 null 时，以 yml 默认子段为基础，用 settings.json 子段中非 null
	 * 字段逐个覆盖</li>
	 * </ol>
	 * <p>
	 * 字段级合并保证合并后子段字段完整（yml 已完整提供默认值），避免 settings.json 中只 PATCH 一个字段导致其他字段为 null 的自动拆箱
	 * NPE。
	 * </p>
	 */
	private ChatSettings.ChatSection mergeChat(ChatSettings.ChatSection ymlDefault, ChatSettings.ChatSection override) {
		if (override == null) {
			return ymlDefault;
		}
		return new ChatSettings.ChatSection(mergeAsk(ymlDefault.ask(), override.ask()),
				mergeCompaction(ymlDefault.compaction(), override.compaction()),
				mergeLlmHttp(ymlDefault.llmHttp(), override.llmHttp()),
				mergeRetry(ymlDefault.retry(), override.retry()), mergeTurn(ymlDefault.turn(), override.turn()),
				mergeTodo(ymlDefault.todo(), override.todo()), mergeDebug(ymlDefault.debug(), override.debug()),
				mergeSse(ymlDefault.sse(), override.sse()), mergeEvent(ymlDefault.event(), override.event()),
				mergePrompt(ymlDefault.prompt(), override.prompt()),
				mergeHiddenTools(ymlDefault.hiddenTools(), override.hiddenTools()),
				mergeCompatibility(ymlDefault.compatibility(), override.compatibility()),
				mergeContentSensing(ymlDefault.contentSensing(), override.contentSensing()),
				// permissionMode 为标量字段：settings.json 未覆盖（null）时回退 yml 默认，对齐字段级合并语义
				override.permissionMode() != null ? override.permissionMode() : ymlDefault.permissionMode());
	}

	/**
	 * 合并 contentSensing 子段（字段级合并，ymlDefault 必非 null，语义同 {@link #mergeChat}）。
	 * <p>
	 * override 某字段非 null 用 override 值，否则回退 yml 默认，支持仅 PATCH {@code dynamic} 单开关。
	 * </p>
	 */
	private ChatSettings.ContentSensing mergeContentSensing(ChatSettings.ContentSensing y,
			ChatSettings.ContentSensing o) {
		if (o == null)
			return y;
		return new ChatSettings.ContentSensing(o.dynamic() != null ? o.dynamic() : y.dynamic());
	}

	/** 合并 hiddenTools 子段（两层合并，ymlDefault 必非 null，语义同 {@link #mergeChat}） */
	private ChatSettings.HiddenTools mergeHiddenTools(ChatSettings.HiddenTools y, ChatSettings.HiddenTools o) {
		if (o == null)
			return y;
		return new ChatSettings.HiddenTools(o.mode());
	}

	/**
	 * 合并 compatibility 子段（字段级合并，ymlDefault 必非 null，语义同 {@link #mergeChat}）。
	 * <p>
	 * 三个工具开关独立合并：override 某字段非 null 用 override 值，否则回退 yml 默认， 支持用户仅 PATCH 单个开关（如只开
	 * trae）而不影响其余两个开关的既有值。
	 * </p>
	 */
	private ChatSettings.Compatibility mergeCompatibility(ChatSettings.Compatibility y, ChatSettings.Compatibility o) {
		if (o == null)
			return y;
		return new ChatSettings.Compatibility(o.trae() != null ? o.trae() : y.trae(),
				o.claudeCode() != null ? o.claudeCode() : y.claudeCode(), o.codex() != null ? o.codex() : y.codex());
	}

	/** 合并 tools 段（两层合并，ymlDefault 必非 null，语义同 {@link #mergeChat}） */
	private ChatSettings.ToolsSection mergeTools(ChatSettings.ToolsSection ymlDefault,
			ChatSettings.ToolsSection override) {
		if (override == null) {
			return ymlDefault;
		}
		return new ChatSettings.ToolsSection(mergeBash(ymlDefault.bash(), override.bash()),
				mergeSandbox(ymlDefault.sandbox(), override.sandbox()), mergeRead(ymlDefault.read(), override.read()),
				mergeSubagent(ymlDefault.subagent(), override.subagent()), mergeWeb(ymlDefault.web(), override.web()),
				mergeCommon(ymlDefault.common(), override.common()),
				mergeFileEdit(ymlDefault.fileEdit(), override.fileEdit()),
				mergeFileWrite(ymlDefault.fileWrite(), override.fileWrite()),
				mergeWorkflow(ymlDefault.workflow(), override.workflow()),
				mergeSkill(ymlDefault.skill(), override.skill()), mergeReport(ymlDefault.report(), override.report()));
	}

	/** 合并 mcp 段（两层合并，ymlDefault 必非 null，语义同 {@link #mergeChat}） */
	private ChatSettings.McpSection mergeMcp(ChatSettings.McpSection ymlDefault, ChatSettings.McpSection override) {
		if (override == null) {
			return ymlDefault;
		}
		return new ChatSettings.McpSection(override.enabled(),
				override.defaultTimeoutMs() != null ? override.defaultTimeoutMs() : ymlDefault.defaultTimeoutMs(),
				override.defaultInitTimeoutMs() != null ? override.defaultInitTimeoutMs()
						: ymlDefault.defaultInitTimeoutMs(),
				mergeOAuth(ymlDefault.oauth(), override.oauth()));
	}

	/** 合并 agents 段（两层合并，ymlDefault 必非 null，语义同 {@link #mergeChat}） */
	private ChatSettings.AgentsSection mergeAgents(ChatSettings.AgentsSection ymlDefault,
			ChatSettings.AgentsSection override) {
		if (override == null) {
			return ymlDefault;
		}
		return new ChatSettings.AgentsSection(
				override.defaultMaxSteps() != null ? override.defaultMaxSteps() : ymlDefault.defaultMaxSteps());
	}

	/**
	 * 合并 memory 段（两层合并，ymlDefault 必非 null，语义同 {@link #mergeChat}）。
	 * <p>
	 * embedding 能力已独立为 {@code embeddingModels} 段（见 {@link ConfigSegment#EMBEDDING}），本段仅合并
	 * {@code embeddingModel} 选择（纯用户覆盖项，无 yml 默认值，override 非 null 时直接采用）。 storePath
	 * 为「重启生效」配置（向量库启动时持引用），lifecycle/maxExtractLength/embeddingModel 为「即时生效」配置——
	 * 合并后快照始终反映 settings.json 最新覆盖值，消费方按各自生效语义读取。
	 * </p>
	 */
	private ChatSettings.MemorySection mergeMemory(ChatSettings.MemorySection ymlDefault,
			ChatSettings.MemorySection override) {
		if (override == null) {
			return ymlDefault;
		}
		return new ChatSettings.MemorySection(override.enabled() != null ? override.enabled() : ymlDefault.enabled(),
				override.autoRevectorizeOnModelChange() != null ? override.autoRevectorizeOnModelChange()
						: ymlDefault.autoRevectorizeOnModelChange(),
				override.embeddingModel() != null ? override.embeddingModel() : ymlDefault.embeddingModel(),
				override.storageMode() != null ? override.storageMode() : ymlDefault.storageMode(),
				mergeDocumentStore(ymlDefault.documentStore(), override.documentStore()),
				mergeVectorStore(ymlDefault.vectorStore(), override.vectorStore()),
				override.maxExtractLength() != null ? override.maxExtractLength() : ymlDefault.maxExtractLength(),
				override.compactionSummaryMaxChars() != null ? override.compactionSummaryMaxChars()
						: ymlDefault.compactionSummaryMaxChars(),
				mergeLifecycle(ymlDefault.lifecycle(), override.lifecycle()),
				override.maxContentLength() != null ? override.maxContentLength() : ymlDefault.maxContentLength(),
				override.maxActiveMemories() != null ? override.maxActiveMemories() : ymlDefault.maxActiveMemories());
	}

	/** 合并文档型范式子段（字段级合并：ymlDefault 必非 null，由 yml 完整默认值保证） */
	private ChatSettings.MemorySection.DocumentStore mergeDocumentStore(ChatSettings.MemorySection.DocumentStore dflt,
			ChatSettings.MemorySection.DocumentStore override) {
		if (override == null) {
			return dflt;
		}
		return new ChatSettings.MemorySection.DocumentStore(
				override.format() != null ? override.format() : dflt.format(),
				override.storePath() != null ? override.storePath() : dflt.storePath());
	}

	/** 合并向量化范式子段（字段级合并：ymlDefault 必非 null，由 yml 完整默认值保证） */
	private ChatSettings.MemorySection.VectorStoreSection mergeVectorStore(
			ChatSettings.MemorySection.VectorStoreSection dflt,
			ChatSettings.MemorySection.VectorStoreSection override) {
		if (override == null) {
			return dflt;
		}
		return new ChatSettings.MemorySection.VectorStoreSection(
				override.engine() != null ? override.engine() : dflt.engine(),
				override.storePath() != null ? override.storePath() : dflt.storePath(),
				mergeEngineParams(dflt.engineParams(), override.engineParams()));
	}

	/**
	 * 按「引擎 -> 参数」合并连接参数：override 中存在的引擎/键覆盖 yml 默认。
	 * <p>
	 * settings.json 中 null 删除经 applyPatch 物理移除，存在的键即用户覆盖项；值为 null 的键忽略（回退 yml）。
	 * </p>
	 */
	private static Map<String, Map<String, String>> mergeEngineParams(Map<String, Map<String, String>> y,
			Map<String, Map<String, String>> o) {
		if (o == null || o.isEmpty()) {
			return y;
		}
		Map<String, Map<String, String>> merged = new LinkedHashMap<>(y != null ? y : Map.of());
		o.forEach((engine, params) -> {
			Map<String, String> base = new LinkedHashMap<>(merged.getOrDefault(engine, Map.of()));
			if (params != null) {
				params.forEach((key, value) -> {
					if (key != null && value != null) {
						base.put(key, value);
					}
				});
			}
			merged.put(engine, Map.copyOf(base));
		});
		return Map.copyOf(merged);
	}

	private ChatSettings.MemorySection.Lifecycle mergeLifecycle(ChatSettings.MemorySection.Lifecycle y,
			ChatSettings.MemorySection.Lifecycle o) {
		if (o == null) {
			return y;
		}
		return new ChatSettings.MemorySection.Lifecycle(
				o.archiveScoreBelow() != null ? o.archiveScoreBelow() : y.archiveScoreBelow(),
				o.archiveAfterDays() != null ? o.archiveAfterDays() : y.archiveAfterDays(),
				o.purgeDeletedAfterDays() != null ? o.purgeDeletedAfterDays() : y.purgeDeletedAfterDays(),
				o.minImportance() != null ? o.minImportance() : y.minImportance(),
				o.supersedeScanEnabled() != null ? o.supersedeScanEnabled() : y.supersedeScanEnabled(),
				o.supersedeSimilarityThreshold() != null ? o.supersedeSimilarityThreshold()
						: y.supersedeSimilarityThreshold());
	}

	// ==================== chat 段子段合并（y 子段必非 null，由 yml 完整默认值保证） ====================

	private ChatSettings.Ask mergeAsk(ChatSettings.Ask y, ChatSettings.Ask o) {
		if (o == null)
			return y;
		return new ChatSettings.Ask(o.timeoutSeconds() != null ? o.timeoutSeconds() : y.timeoutSeconds());
	}

	private ChatSettings.Compaction mergeCompaction(ChatSettings.Compaction y, ChatSettings.Compaction o) {
		if (o == null)
			return y;
		return new ChatSettings.Compaction(o.tailTurns() != null ? o.tailTurns() : y.tailTurns(),
				o.preserveRecentTokens() != null ? o.preserveRecentTokens() : y.preserveRecentTokens(),
				o.warningThresholdPct() != null ? o.warningThresholdPct() : y.warningThresholdPct(),
				o.autoCompactThresholdPct() != null ? o.autoCompactThresholdPct() : y.autoCompactThresholdPct(),
				o.hardLimitThresholdPct() != null ? o.hardLimitThresholdPct() : y.hardLimitThresholdPct(),
				o.reservedTokens() != null ? o.reservedTokens() : y.reservedTokens(),
				o.microcompactKeepRecent() != null ? o.microcompactKeepRecent() : y.microcompactKeepRecent(),
				o.microcompactToolWhitelist() != null ? o.microcompactToolWhitelist() : y.microcompactToolWhitelist(),
				o.pruneEnabled() != null ? o.pruneEnabled() : y.pruneEnabled(),
				o.pruneProtectTokens() != null ? o.pruneProtectTokens() : y.pruneProtectTokens(),
				o.pruneMinimumTokens() != null ? o.pruneMinimumTokens() : y.pruneMinimumTokens(),
				o.perTurnBudgetTokens() != null ? o.perTurnBudgetTokens() : y.perTurnBudgetTokens(),
				o.budgetPreviewChars() != null ? o.budgetPreviewChars() : y.budgetPreviewChars(),
				o.summaryToolOutputMaxChars() != null ? o.summaryToolOutputMaxChars() : y.summaryToolOutputMaxChars(),
				o.cacheTtlMinutes() != null ? o.cacheTtlMinutes() : y.cacheTtlMinutes(),
				o.sessionInactiveArchiveDays() != null ? o.sessionInactiveArchiveDays()
						: y.sessionInactiveArchiveDays(),
				o.sessionInactiveDeleteDays() != null ? o.sessionInactiveDeleteDays() : y.sessionInactiveDeleteDays());
	}

	private ChatSettings.LlmHttp mergeLlmHttp(ChatSettings.LlmHttp y, ChatSettings.LlmHttp o) {
		if (o == null)
			return y;
		return new ChatSettings.LlmHttp(
				o.callTimeoutSeconds() != null ? o.callTimeoutSeconds() : y.callTimeoutSeconds(),
				o.chunkTimeoutSeconds() != null ? o.chunkTimeoutSeconds() : y.chunkTimeoutSeconds());
	}

	private ChatSettings.Retry mergeRetry(ChatSettings.Retry y, ChatSettings.Retry o) {
		if (o == null)
			return y;
		return new ChatSettings.Retry(o.maxAttempts() != null ? o.maxAttempts() : y.maxAttempts(),
				o.backoffInitialMs() != null ? o.backoffInitialMs() : y.backoffInitialMs(),
				o.backoffMaxMs() != null ? o.backoffMaxMs() : y.backoffMaxMs());
	}

	private ChatSettings.Turn mergeTurn(ChatSettings.Turn y, ChatSettings.Turn o) {
		if (o == null)
			return y;
		return new ChatSettings.Turn(o.defaultLimit() != null ? o.defaultLimit() : y.defaultLimit(),
				o.maxLimit() != null ? o.maxLimit() : y.maxLimit());
	}

	private ChatSettings.Todo mergeTodo(ChatSettings.Todo y, ChatSettings.Todo o) {
		if (o == null)
			return y;
		return new ChatSettings.Todo(o.maxItems() != null ? o.maxItems() : y.maxItems());
	}

	private ChatSettings.Debug mergeDebug(ChatSettings.Debug y, ChatSettings.Debug o) {
		if (o == null)
			return y;
		return new ChatSettings.Debug(o.llmHttpEnabled(),
				o.llmHttpRequestEnabled() != null ? o.llmHttpRequestEnabled() : y.llmHttpRequestEnabled(),
				o.llmHttpResponseEnabled() != null ? o.llmHttpResponseEnabled() : y.llmHttpResponseEnabled());
	}

	private ChatSettings.Sse mergeSse(ChatSettings.Sse y, ChatSettings.Sse o) {
		if (o == null)
			return y;
		return new ChatSettings.Sse(
				o.heartbeatIntervalSeconds() != null ? o.heartbeatIntervalSeconds() : y.heartbeatIntervalSeconds());
	}

	private ChatSettings.Event mergeEvent(ChatSettings.Event y, ChatSettings.Event o) {
		if (o == null)
			return y;
		return new ChatSettings.Event(o.sinkBufferSize() != null ? o.sinkBufferSize() : y.sinkBufferSize());
	}

	private ChatSettings.Prompt mergePrompt(ChatSettings.Prompt y, ChatSettings.Prompt o) {
		if (o == null)
			return y;
		return new ChatSettings.Prompt(o.gitRootMaxDepth() != null ? o.gitRootMaxDepth() : y.gitRootMaxDepth(),
				o.bashDetectTimeoutMs() != null ? o.bashDetectTimeoutMs() : y.bashDetectTimeoutMs());
	}

	// ==================== tools 段子段合并（y 子段必非 null，由 yml 完整默认值保证） ====================

	private ToolConfigPort.Bash mergeBash(ToolConfigPort.Bash y, ToolConfigPort.Bash o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Bash(o.defaultTimeout() != null ? o.defaultTimeout() : y.defaultTimeout(),
				o.maxTimeout() != null ? o.maxTimeout() : y.maxTimeout(),
				o.maxOutputBytes() != null ? o.maxOutputBytes() : y.maxOutputBytes(),
				mergePowerShell(y.powershell(), o.powershell()));
	}

	private ToolConfigPort.Sandbox mergeSandbox(ToolConfigPort.Sandbox y, ToolConfigPort.Sandbox o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Sandbox(o.enabled() != null ? o.enabled() : y.enabled(),
				o.image() != null ? o.image() : y.image(),
				o.workspaceRoot() != null ? o.workspaceRoot() : y.workspaceRoot());
	}

	private ToolConfigPort.Bash.PowerShell mergePowerShell(ToolConfigPort.Bash.PowerShell y,
			ToolConfigPort.Bash.PowerShell o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Bash.PowerShell(
				o.maxCommandLength() != null ? o.maxCommandLength() : y.maxCommandLength(),
				o.detectTimeoutMs() != null ? o.detectTimeoutMs() : y.detectTimeoutMs());
	}

	private ToolConfigPort.Read mergeRead(ToolConfigPort.Read y, ToolConfigPort.Read o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Read(o.maxLines() != null ? o.maxLines() : y.maxLines(),
				o.outputRatio() != null ? o.outputRatio() : y.outputRatio(), mergePdf(y.pdf(), o.pdf()));
	}

	private ToolConfigPort.Read.Pdf mergePdf(ToolConfigPort.Read.Pdf y, ToolConfigPort.Read.Pdf o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Read.Pdf(o.maxPages() != null ? o.maxPages() : y.maxPages(),
				o.maxSizeBytes() != null ? o.maxSizeBytes() : y.maxSizeBytes());
	}

	private ToolConfigPort.Subagent mergeSubagent(ToolConfigPort.Subagent y, ToolConfigPort.Subagent o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Subagent(o.timeoutMinutes() != null ? o.timeoutMinutes() : y.timeoutMinutes(),
				o.maxDepth() != null ? o.maxDepth() : y.maxDepth(),
				o.descriptionLogMaxLength() != null ? o.descriptionLogMaxLength() : y.descriptionLogMaxLength());
	}

	private ToolConfigPort.Web mergeWeb(ToolConfigPort.Web y, ToolConfigPort.Web o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Web(mergeSearch(y.search(), o.search()), mergeFetch(y.fetch(), o.fetch()));
	}

	private ToolConfigPort.Web.Search mergeSearch(ToolConfigPort.Web.Search y, ToolConfigPort.Web.Search o) {
		if (o == null)
			return y;
		// ponytail: provider（serpEngines/antiCrawl/health）为引用类型，非 null 时整体替换。
		// bocha/searxng/anysearch/mega 这些可被「字段级 PATCH 只改其中一个字段」的子段，统一做字段级合并，
		// 缺省字段从 yml 兜底，避免整体替换让未传字段变 null，违反「业务代码禁止 null 兜底」规则。
		return new ToolConfigPort.Web.Search(o.timeoutMs() != null ? o.timeoutMs() : y.timeoutMs(),
				o.defaultCount() != null ? o.defaultCount() : y.defaultCount(),
				o.connectTimeoutCapMs() != null ? o.connectTimeoutCapMs() : y.connectTimeoutCapMs(),
				o.provider() != null ? o.provider() : y.provider(), mergeBocha(y.bocha(), o.bocha()),
				mergeAnysearch(y.anysearch(), o.anysearch()), mergeSearxng(y.searxng(), o.searxng()),
				o.serpEngines() != null ? o.serpEngines() : y.serpEngines(), mergeMega(y.mega(), o.mega()),
				o.antiCrawl() != null ? o.antiCrawl() : y.antiCrawl(), o.health() != null ? o.health() : y.health());
	}

	/**
	 * 合并 bocha 子段（字段级合并，缺省字段从 yml 兜底）。
	 * <p>
	 * 与 mega 同理：apiKey/baseUrl 常被 PATCH 部分更新（如仅补 apiKey），整体替换会让 baseUrl 变 null， 导致
	 * {@code BochaSearchProvider} 探针/搜索 NPE。字段级合并保证配置层就给出非 null 值。
	 * </p>
	 */
	private ToolConfigPort.Web.Search.Bocha mergeBocha(ToolConfigPort.Web.Search.Bocha y,
			ToolConfigPort.Web.Search.Bocha o) {
		if (o == null) {
			return y;
		}
		if (y == null) {
			return o;
		}
		return new ToolConfigPort.Web.Search.Bocha(o.apiKey() != null ? o.apiKey() : y.apiKey(),
				o.baseUrl() != null ? o.baseUrl() : y.baseUrl());
	}

	/**
	 * 合并 anysearch 子段（字段级合并，缺省字段从 yml 兜底）。
	 * <p>
	 * 与 mega 同理：apiKey/baseUrl 常被 PATCH 部分更新（如仅补 apiKey），整体替换会让 baseUrl 变 null， 导致
	 * {@code AnySearchSearchProvider} 探针/搜索 NPE。字段级合并保证配置层就给出非 null 值。
	 * </p>
	 */
	private ToolConfigPort.Web.Search.Anysearch mergeAnysearch(ToolConfigPort.Web.Search.Anysearch y,
			ToolConfigPort.Web.Search.Anysearch o) {
		if (o == null) {
			return y;
		}
		if (y == null) {
			return o;
		}
		return new ToolConfigPort.Web.Search.Anysearch(o.apiKey() != null ? o.apiKey() : y.apiKey(),
				o.baseUrl() != null ? o.baseUrl() : y.baseUrl());
	}

	/**
	 * 合并 searxng 子段（字段级合并，缺省字段从 yml 兜底）。
	 * <p>
	 * 与 mega 同理：baseUrl 常被 PATCH 部分更新，整体替换会让未传字段变 null，导致 {@code SearxngSearchProvider}
	 * 探针/搜索 NPE。字段级合并保证配置层就给出非 null 值。
	 * </p>
	 */
	private ToolConfigPort.Web.Search.SearXng mergeSearxng(ToolConfigPort.Web.Search.SearXng y,
			ToolConfigPort.Web.Search.SearXng o) {
		if (o == null) {
			return y;
		}
		if (y == null) {
			return o;
		}
		return new ToolConfigPort.Web.Search.SearXng(o.baseUrl() != null ? o.baseUrl() : y.baseUrl());
	}

	/**
	 * 合并 mega 子段（字段级合并，缺省字段从 yml 兜底）。
	 * <p>
	 * 与 bocha/searxng 等整体替换不同，mega 的三个字段（engines/perEngineCount/
	 * aggregateTimeoutSeconds）经常被 PATCH 部分更新， 整体替换会让未传字段变 null，导致
	 * {@code MegaSearchProvider} 业务代码 NPE。 字段级合并保证配置层就给出非 null 值，符合「业务代码禁止 null 兜底」规则。
	 * </p>
	 */
	private ToolConfigPort.Web.Search.Mega mergeMega(ToolConfigPort.Web.Search.Mega y,
			ToolConfigPort.Web.Search.Mega o) {
		if (o == null) {
			return y;
		}
		if (y == null) {
			return o;
		}
		return new ToolConfigPort.Web.Search.Mega(o.engines() != null ? o.engines() : y.engines(),
				o.perEngineCount() != null ? o.perEngineCount() : y.perEngineCount(),
				o.aggregateTimeoutSeconds() != null ? o.aggregateTimeoutSeconds() : y.aggregateTimeoutSeconds());
	}

	private ToolConfigPort.Web.Fetch mergeFetch(ToolConfigPort.Web.Fetch y, ToolConfigPort.Web.Fetch o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Web.Fetch(o.timeoutMs() != null ? o.timeoutMs() : y.timeoutMs(),
				o.maxBytes() != null ? o.maxBytes() : y.maxBytes(),
				o.connectTimeoutCapMs() != null ? o.connectTimeoutCapMs() : y.connectTimeoutCapMs(),
				o.ssrfBlockedHosts() != null ? o.ssrfBlockedHosts() : y.ssrfBlockedHosts(),
				mergeFilter(y.filter(), o.filter()));
	}

	/**
	 * 合并 fetch.filter 子段（字段级合并，缺省字段从 yml 兜底）。
	 * <p>
	 * filter 三个子段（defaultStrategy/pruning/bm25/maxFitChars）都可能被 PATCH 部分更新， 整体替换会让未传 字段变
	 * null，导致 {@code PruningContentFilter}/{@code Bm25ContentFilter} 业务代码 NPE。 字段级合并保证
	 * 配置层就给出非 null 值，符合「业务代码禁止 null 兜底」规则。
	 * </p>
	 */
	private ToolConfigPort.Web.Fetch.Filter mergeFilter(ToolConfigPort.Web.Fetch.Filter y,
			ToolConfigPort.Web.Fetch.Filter o) {
		if (o == null) {
			return y;
		}
		if (y == null) {
			return o;
		}
		return new ToolConfigPort.Web.Fetch.Filter(
				o.defaultStrategy() != null ? o.defaultStrategy() : y.defaultStrategy(),
				mergePruning(y.pruning(), o.pruning()), mergeBm25(y.bm25(), o.bm25()),
				o.maxFitChars() != null ? o.maxFitChars() : y.maxFitChars());
	}

	private ToolConfigPort.Web.Fetch.Filter.Pruning mergePruning(ToolConfigPort.Web.Fetch.Filter.Pruning y,
			ToolConfigPort.Web.Fetch.Filter.Pruning o) {
		if (o == null) {
			return y;
		}
		if (y == null) {
			return o;
		}
		return new ToolConfigPort.Web.Fetch.Filter.Pruning(o.threshold() != null ? o.threshold() : y.threshold(),
				o.thresholdType() != null ? o.thresholdType() : y.thresholdType(),
				o.minWordThreshold() != null ? o.minWordThreshold() : y.minWordThreshold());
	}

	private ToolConfigPort.Web.Fetch.Filter.Bm25 mergeBm25(ToolConfigPort.Web.Fetch.Filter.Bm25 y,
			ToolConfigPort.Web.Fetch.Filter.Bm25 o) {
		if (o == null) {
			return y;
		}
		if (y == null) {
			return o;
		}
		return new ToolConfigPort.Web.Fetch.Filter.Bm25(o.threshold() != null ? o.threshold() : y.threshold(),
				o.topK() != null ? o.topK() : y.topK());
	}

	private ToolConfigPort.Common mergeCommon(ToolConfigPort.Common y, ToolConfigPort.Common o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Common(o.maxOutputLength() != null ? o.maxOutputLength() : y.maxOutputLength());
	}

	private ToolConfigPort.FileEdit mergeFileEdit(ToolConfigPort.FileEdit y, ToolConfigPort.FileEdit o) {
		if (o == null)
			return y;
		return new ToolConfigPort.FileEdit(o.maxFileSizeBytes() != null ? o.maxFileSizeBytes() : y.maxFileSizeBytes());
	}

	private ToolConfigPort.FileWrite mergeFileWrite(ToolConfigPort.FileWrite y, ToolConfigPort.FileWrite o) {
		if (o == null)
			return y;
		return new ToolConfigPort.FileWrite(o.maxSize() != null ? o.maxSize() : y.maxSize(),
				o.structuredContentLimit() != null ? o.structuredContentLimit() : y.structuredContentLimit(),
				o.structuredContentLineLimit() != null ? o.structuredContentLineLimit()
						: y.structuredContentLineLimit());
	}

	private ToolConfigPort.Workflow mergeWorkflow(ToolConfigPort.Workflow y, ToolConfigPort.Workflow o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Workflow(o.maxScriptLength() != null ? o.maxScriptLength() : y.maxScriptLength());
	}

	private ToolConfigPort.Skill mergeSkill(ToolConfigPort.Skill y, ToolConfigPort.Skill o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Skill(o.timeoutSeconds() != null ? o.timeoutSeconds() : y.timeoutSeconds(),
				o.maxNameLength() != null ? o.maxNameLength() : y.maxNameLength(),
				o.maxDescriptionLength() != null ? o.maxDescriptionLength() : y.maxDescriptionLength(),
				o.fileLimit() != null ? o.fileLimit() : y.fileLimit(),
				o.sampleDepth() != null ? o.sampleDepth() : y.sampleDepth());
	}

	private ToolConfigPort.Report mergeReport(ToolConfigPort.Report y, ToolConfigPort.Report o) {
		if (o == null)
			return y;
		return new ToolConfigPort.Report(o.maxFindings() != null ? o.maxFindings() : y.maxFindings());
	}

	// ==================== mcp 段子段合并（y 子段必非 null，由 yml 完整默认值保证） ====================

	private ChatSettings.OAuth mergeOAuth(ChatSettings.OAuth y, ChatSettings.OAuth o) {
		if (o == null)
			return y;
		return new ChatSettings.OAuth(o.stateTtlMinutes() != null ? o.stateTtlMinutes() : y.stateTtlMinutes(),
				mergeOAuthHttp(y.http(), o.http()));
	}

	private ChatSettings.OAuth.Http mergeOAuthHttp(ChatSettings.OAuth.Http y, ChatSettings.OAuth.Http o) {
		if (o == null)
			return y;
		return new ChatSettings.OAuth.Http(
				o.connectTimeoutSeconds() != null ? o.connectTimeoutSeconds() : y.connectTimeoutSeconds(),
				o.readTimeoutSeconds() != null ? o.readTimeoutSeconds() : y.readTimeoutSeconds());
	}

	/**
	 * 返回当前生效的业务配置快照（不可变引用）。
	 * <p>
	 * 调用方拿到的快照引用不会被修改，多次调用之间可能拿到不同版本（PATCH 后）， 但每次调用拿到的总是一致版本。
	 * </p>
	 * @return 当前生效快照（非 null；启动后必有值）
	 */
	public BusinessConfigSnapshot current() {
		return snapshot;
	}

	/**
	 * 返回 yml 默认值快照（用于元数据 defaultValue 展示，避免在每次请求中重复绑定）。
	 * <p>
	 * 启动时一次绑定缓存，运行期不可变；修改 yml 需重启后端生效。
	 * </p>
	 */
	public BusinessConfigSnapshot ymlDefaults() {
		return new BusinessConfigSnapshot(ymlChat, ymlTools, ymlMcp, ymlAgents, ymlMemory, null, List.of());
	}

	/**
	 * PATCH 业务配置段并立即生效。
	 * <p>
	 * 流程：
	 * </p>
	 * <ol>
	 * <li>调 {@link ChatSettingsProvider#patchAndSave(Map)} 写盘 + 元数据校验 +
	 * 返回覆盖项快照（ChatSettings）</li>
	 * <li>重新合并 yml 默认 + 新覆盖项 → newSnapshot</li>
	 * <li>比较 previous 与 newSnapshot：广播 compatibility 变化（内容 Loader 感知目录随开关变化需重扫）</li>
	 * <li>{@code volatile snapshot = newSnapshot}</li>
	 * </ol>
	 * <p>
	 * 同步串行化：PATCH 是低频操作（用户手动改配置），用 {@code patchLock} 保证写-合并-发布原子性， 避免并发 PATCH
	 * 导致事件乱序或快照回退。
	 * </p>
	 * @param patches 字段路径→值（如 {@code "chat.ask.timeoutSeconds"→120}，{@code null} 表示删除该字段）
	 * @return 合并后的新业务配置快照（与 {@link #current()} 一致）
	 */
	public BusinessConfigSnapshot patchAndSave(Map<String, Object> patches) {
		patchLock.lock();
		try {
			// 1. 写盘 + 校验 + 返回覆盖项（ChatSettingsProvider 负责）
			chatSettingsProvider.patchAndSave(patches);
			// 2. 重新合并得到新快照
			BusinessConfigSnapshot previous = this.snapshot;
			BusinessConfigSnapshot newSnapshot = merge();
			// 3. 比较并发布事件（previous 与 newSnapshot 内容不同才发布；previous 必非 null，由 init() 初始化）
			if (!previous.equals(newSnapshot)) {
				this.snapshot = newSnapshot;
				// 细粒度副作用：显式广播 compatibility 变化（内容 Loader 感知目录随开关变化需重扫）。
				// ponytail: 本全量 PATCH 入口在当前前端路径已无调用方（设置页走 patchSegment），此处仅保证
				// 兼容开关变化不被遗漏；其余段的副作用统一由 patchSegment 段级事件承担。历史整快照
				// SettingsChangedEvent 已废弃移除。
				publishCompatibilityIfChanged(previous.chat(), newSnapshot.chat(), Instant.now());
				log.info("[CONFIG-HOLDER] 业务配置变更: {} → {}", previous, newSnapshot);
			}
			return newSnapshot;
		}
		finally {
			patchLock.unlock();
		}
	}

	/**
	 * PATCH 指定功能段并立即生效（按段发对应副作用事件）。
	 * <p>
	 * 流程：
	 * </p>
	 * <ol>
	 * <li>调 {@link ChatSettingsProvider#patchSegmentAndSave(ConfigSegment, Map)} 写盘 +
	 * 按段校验</li>
	 * <li>model/tts/asr/embedding 段特殊处理：不走合并（无 yml 默认），直接发各自副作用事件
	 * （model→{@link ModelConfigChangedEvent}，embedding→{@link EmbeddingConfigChangedEvent}）</li>
	 * <li>业务段：重新合并 → 比较 → 更新快照 → 按段发事件（chat/web/mcp 有副作用，
	 * appearance/workspaces/tools/agents/memory 无）</li>
	 * </ol>
	 * <p>
	 * 同步串行化保证写-合并-发布原子性，与 {@link #patchAndSave(Map)} 一致。
	 * </p>
	 * @param segment 配置功能段
	 * @param patches 字段路径→值（相对段根），null 值表示删除字段
	 * @return 合并后的新业务配置快照（model/tts/asr/embedding 段返回未变更的旧快照）
	 */
	@Override
	public BusinessConfigSnapshot patchSegment(ConfigSegment segment, Map<String, Object> patches) {
		patchLock.lock();
		try {
			// 0. 记忆存储引擎探活（先验证后写入）：切换存储类型时，若新引擎不可用则抛异常中止写盘，回退保留旧配置
			if (segment == ConfigSegment.MEMORY) {
				MemoryStoreProbePort probe = memoryStoreProbeProvider.getIfAvailable();
				if (probe != null) {
					probe.validateAndProbe(patches);
				}
			}
			// 1. 写盘 + 按段校验
			chatSettingsProvider.patchSegmentAndSave(segment, patches);
			// 2. 无 yml 默认值的段（model/tts/asr/embedding）不走合并，直接发各自事件（listener 内 reload）
			if (segment == ConfigSegment.MODEL) {
				eventPublisher.publishEvent(new ModelConfigChangedEvent(Instant.now()));
				log.info("[CONFIG-HOLDER] model 段变更，已发布 ModelConfigChangedEvent");
				return this.snapshot;
			}
			if (segment == ConfigSegment.TTS) {
				eventPublisher.publishEvent(new TtsConfigChangedEvent(Instant.now()));
				log.info("[CONFIG-HOLDER] tts 段变更，已发布 TtsConfigChangedEvent");
				return this.snapshot;
			}
			if (segment == ConfigSegment.ASR) {
				eventPublisher.publishEvent(new AsrConfigChangedEvent(Instant.now()));
				log.info("[CONFIG-HOLDER] asr 段变更，已发布 AsrConfigChangedEvent");
				return this.snapshot;
			}
			if (segment == ConfigSegment.EMBEDDING) {
				eventPublisher.publishEvent(new EmbeddingConfigChangedEvent(Instant.now()));
				log.info("[CONFIG-HOLDER] embedding 段变更，已发布 EmbeddingConfigChangedEvent");
				return this.snapshot;
			}
			// 3. 业务段：重新合并 + 比较 + 发段级事件
			BusinessConfigSnapshot previous = this.snapshot;
			BusinessConfigSnapshot newSnapshot = merge();
			if (previous.equals(newSnapshot)) {
				return newSnapshot; // 无变化（如 PATCH 了已被 yml 默认覆盖的相同值）
			}
			this.snapshot = newSnapshot;
			publishSegmentEvent(segment, previous, newSnapshot);
			log.info("[CONFIG-HOLDER] 段 {} 变更: {} → {}", segment, previous, newSnapshot);
			return newSnapshot;
		}
		finally {
			patchLock.unlock();
		}
	}

	/**
	 * 按段发布对应副作用事件。
	 * <p>
	 * 有副作用的段（chat/web/mcp）发布携带 previous/current 的段级事件；memory 段仅在 {@code embeddingModel}
	 * 选择变化时发布 {@code EmbeddingConfigChangedEvent}（触发向量库重建，见
	 * {@code EmbeddingConfigChangedListener}）；
	 * 无副作用的段（appearance/workspaces/tools/agents）不发事件。 embedding 段（独立模型注册） 在
	 * {@link #patchSegment} 直接发布 {@code EmbeddingConfigChangedEvent}，不走本方法。
	 * </p>
	 * @param segment 配置功能段
	 * @param previous 变更前的业务配置快照（必非 null，由 init() 初始化）
	 * @param current 变更后的业务配置快照
	 */
	private void publishSegmentEvent(ConfigSegment segment, BusinessConfigSnapshot previous,
			BusinessConfigSnapshot current) {
		Instant now = Instant.now();
		switch (segment) {
			case CHAT -> {
				eventPublisher.publishEvent(new ChatConfigChangedEvent(previous.chat(), current.chat(), now));
				publishCompatibilityIfChanged(previous.chat(), current.chat(), now);
			}
			case WEB -> eventPublisher
				.publishEvent(new WebConfigChangedEvent(previous.tools().web(), current.tools().web(), now));
			case MCP -> eventPublisher.publishEvent(new McpConfigChangedEvent(previous.mcp(), current.mcp(), now));
			case MEMORY -> {
				// memory 段无常规副作用；仅当 embeddingModel 选择变化时触发向量库重建。
				// 复用 EmbeddingConfigChangedEvent：listener
				// 内部按模型签名（providerKey|modelKey）判断是否实际全量重嵌入。
				ModelSelector prevSel = previous.memory() != null ? previous.memory().embeddingModel() : null;
				ModelSelector currSel = current.memory() != null ? current.memory().embeddingModel() : null;
				if (!Objects.equals(prevSel, currSel)) {
					eventPublisher.publishEvent(new EmbeddingConfigChangedEvent(now));
					log.info("[CONFIG-HOLDER] memory.embeddingModel 变更，已发布 EmbeddingConfigChangedEvent");
				}
				// 存储引擎热切换（探活已在 patchSegment 写盘前把关，失败不写到此处）：
				// 存储范式（storageMode）vector↔document 双向变化都要发事件 —— listener 侧 switchStore()
				// 在文档型范式下安全跳过（返回 false），真正起作用的是 binder.rebind() 重新绑定仓储
				// （vector→document 需切到 markdown 文档仓储）。向量上下文中的引擎（engine/engineParams，
				// 覆盖 file/chroma/milvus）变化仅在向量化范式下触发换连接/重建 store。
				MemoryStorageMode prevMode = modeOf(previous.memory());
				MemoryStorageMode currMode = modeOf(current.memory());
				VectorStoreEngine prevEngine = engineOf(previous.memory());
				VectorStoreEngine currEngine = engineOf(current.memory());
				var prevParams = paramsOf(previous.memory());
				var currParams = paramsOf(current.memory());
				boolean modeChanged = !Objects.equals(prevMode, currMode);
				boolean vectorContextChanged = currMode == MemoryStorageMode.VECTOR
						&& (!Objects.equals(prevEngine, currEngine) || !Objects.equals(prevParams, currParams));
				if (modeChanged || vectorContextChanged) {
					// 事件化热切换：发布事件由 MemoryStoreConfigChangedListener 调 switchStore() +
					// rebind()，解耦
					// Holder
					// 对存储管理器（依赖 Holder 的具体 Bean）的直接依赖，消除 @Lazy 构造器循环依赖
					eventPublisher.publishEvent(new MemoryStoreConfigChangedEvent(now));
					log.info(
							"[CONFIG-HOLDER] memory 存储引擎配置变更已发布 MemoryStoreConfigChangedEvent，"
									+ "mode {} -> {}，engine {} -> {}，engineParams 变更={}",
							prevMode, currMode, prevEngine, currEngine, !Objects.equals(prevParams, currParams));
				}
			}
			default -> {
				// appearance/workspaces/tools/agents 无副作用事件
			}
		}
	}

	/** 读取 memory 段存储范式（storageMode），为空返回 null */
	private static MemoryStorageMode modeOf(ChatSettings.MemorySection m) {
		return m != null ? m.storageMode() : null;
	}

	/** 读取 memory 段向量库引擎（vectorStore.engine），为空返回 null */
	private static VectorStoreEngine engineOf(ChatSettings.MemorySection m) {
		return m != null && m.vectorStore() != null ? m.vectorStore().engine() : null;
	}

	/** 读取 memory 段引擎连接参数袋（vectorStore.engineParams），为空返回 null */
	private static Map<String, Map<String, String>> paramsOf(ChatSettings.MemorySection m) {
		return m != null && m.vectorStore() != null ? m.vectorStore().engineParams() : null;
	}

	/**
	 * diff compatibility 子段，变化则发布 {@link CompatibilityChangedEvent}。
	 * <p>
	 * 仅当三个外部兼容开关（trae/claudeCode/codex）任一真正变化时发布，避免无关 chat 配置（如 compaction 阈值）误触发 内容
	 * Loader 的 reload。previous 可能为 null（首次初始化），此时仅当 current 非 null 且含开启项才发。
	 * </p>
	 * @param prevChat 变更前的 chat 段（可为 null）
	 * @param currChat 变更后的 chat 段
	 * @param now 事件发生时间
	 */
	private void publishCompatibilityIfChanged(ChatSettings.ChatSection prevChat, ChatSettings.ChatSection currChat,
			Instant now) {
		ChatSettings.Compatibility prevCompat = prevChat != null ? prevChat.compatibility() : null;
		ChatSettings.Compatibility currCompat = currChat != null ? currChat.compatibility() : null;
		if (!Objects.equals(prevCompat, currCompat)) {
			eventPublisher.publishEvent(new CompatibilityChangedEvent(prevCompat, currCompat, now));
			log.info("[CONFIG-HOLDER] chat.compatibility 开关变化，已发布 CompatibilityChangedEvent");
		}
	}

	// ==================== ToolConfigPort 实现（委派给 current().tools()，所有子段必非 null）
	// ====================

	@Override
	public Bash bash() {
		return current().tools().bash();
	}

	@Override
	public Sandbox sandbox() {
		return current().tools().sandbox();
	}

	@Override
	public Read read() {
		return current().tools().read();
	}

	@Override
	public Subagent subagent() {
		return current().tools().subagent();
	}

	@Override
	public Web web() {
		return current().tools().web();
	}

	@Override
	public Common common() {
		return current().tools().common();
	}

	@Override
	public FileEdit fileEdit() {
		return current().tools().fileEdit();
	}

	@Override
	public FileWrite fileWrite() {
		return current().tools().fileWrite();
	}

	@Override
	public Workflow workflow() {
		return current().tools().workflow();
	}

	@Override
	public Skill skill() {
		return current().tools().skill();
	}

	@Override
	public Report report() {
		return current().tools().report();
	}

}
