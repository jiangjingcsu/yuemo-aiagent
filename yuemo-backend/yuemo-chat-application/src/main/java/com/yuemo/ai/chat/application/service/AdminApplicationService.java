package com.yuemo.ai.chat.application.service;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDescription;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingTestResult;
import com.yuemo.ai.chat.domain.model.configuration.FieldMeta;
import com.yuemo.ai.chat.domain.model.configuration.ModelSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageSettings;
import com.yuemo.ai.chat.domain.model.configuration.TtsSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.AsrSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.RuleDefinition;
import com.yuemo.ai.chat.domain.model.configuration.YuemoMdDefinition;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.config.ObjectStorageConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ChatSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.EmbeddingSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.TtsSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.AsrSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.RuleFileProvider;
import com.yuemo.ai.chat.domain.port.gateway.YuemoMdProvider;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.AsrProviderRegistryPort;
import com.yuemo.ai.chat.domain.port.registry.EmbeddingProviderRegistryPort;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.registry.TtsProviderRegistryPort;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.domain.port.sandbox.SandboxStatusPort;
import com.yuemo.ai.chat.domain.port.tts.TtsTextSink;
import com.yuemo.ai.chat.domain.port.tts.SystemVoicePort;
import com.yuemo.ai.chat.domain.port.tts.TtsProviderSupport;

import org.springframework.stereotype.Component;

/**
 * 管理操作应用服务（薄委派）。
 *
 * <p>
 * 接口层
 * {@code ReloadController}/{@code *ConfigController}/{@code RulesController}/{@code YuemoMdController}
 * 通过本服务调用 domain 端口（{@link ModelRegistry}、{@link AgentRegistry}、{@link SkillRegistry}、
 * {@link ToolRegistry}、{@link RuleFileProvider}、{@link YuemoMdProvider}、{@link ChatSettingsProvider}），
 * 避免接口层直接依赖 domain 端口，符合 DDD 严格分层 （interface → application → domain）。
 * </p>
 *
 * <p>
 * 业务规则集中在各 Registry/Provider 实现内（重载配置文件、清缓存、重建 ChatClient 等）， 本服务仅做委派。
 * </p>
 *
 * <p>
 * <b>按段配置读写</b>：原单一 {@code getChatSettings/patchChatSettings} 已拆为 9 个段级方法
 * （{@link #getSegment(ConfigSegment)} / {@link #patchSegment(ConfigSegment, Map)} /
 * {@link #listSegmentMetadata(ConfigSegment)}），各段 Controller 调用同一组方法但传不同
 * {@link ConfigSegment}。段级 PATCH 由 {@link BusinessConfigPort#patchSegment} 按段发对应副作用事件
 * （model/tts/asr/embedding/chat/mcp 有副作用，appearance/workspaces/tools/agents 无副作用）。
 * </p>
 *
 * <p>
 * <b>workspaceId → Workspace 转换</b>：设置页的 {@code RulesController}/{@code YuemoMdController} 通过 HTTP
 * {@code ?workspaceId=} 参数定位当前激活工作区。本服务负责把 workspaceId 反查为 Workspace 聚合根再传给 port，
 * 找不到时抛 {@link IllegalArgumentException}（全局异常处理器返 400）。 这保持 port 一致接收 Workspace 的纯粹性，
 * 由 application 层负责聚合根获取。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["*ConfigController 传 ConfigSegment"] --> B["AdminApplicationService.getSegment/patchSegment"]
 *     B --> C{"segment 类型"}
 *     C -->|MODEL| D["chatSettingsProvider.load 投影为 ModelSegmentValue"]
 *     C -->|APPEARANCE/WORKSPACES| E["chatSettingsProvider.load 取 theme/trustedWorkspaces"]
 *     C -->|CHAT/TOOLS/MCP/AGENTS| F["businessConfigPort.current 取合并后 section"]
 *     G["patchSegment"] --> M{"MEMORY 段?"}
 *     M -->|是| N["validateMemoryEmbedding\nenabled=true 时嵌入模型必选 + 探活"]
 *     N -->|校验失败 抛 IAE 400| O["配置不生效"]
 *     M -->|否/通过| H["businessConfigPort.patchSegment 写盘+按段校验+发事件"]
 *     H --> I["getSegment 返回新值"]
 * ```
 * @formatter:on
 */
@Component
public final class AdminApplicationService {

	private final ModelRegistry modelRegistry;

	private final AgentRegistry agentRegistry;

	private final SkillRegistry skillRegistry;

	private final ToolRegistry toolRegistry;

	private final RuleFileProvider ruleFileProvider;

	private final YuemoMdProvider yuemoMdProvider;

	private final ChatSettingsProvider chatSettingsProvider;

	private final TtsSettingsProvider ttsSettingsProvider;

	private final AsrSettingsProvider asrSettingsProvider;

	private final EmbeddingSettingsProvider embeddingSettingsProvider;

	private final TtsTextSink ttsTextSink;

	private final SystemVoicePort systemVoicePort;

	private final BusinessConfigPort businessConfigPort;

	private final WorkspaceRepository workspaceRepository;

	private final SandboxStatusPort sandboxStatusPort;

	private final ObjectStorageConfigPort objectStorageConfigPort;

	/** TTS Provider 注册中心端口（重载 = 重建全部 TtsProvider 实例） */
	private final TtsProviderRegistryPort ttsProviderRegistryPort;

	/** ASR Provider 注册中心端口（重载 = 重建全部 AsrProvider 实例） */
	private final AsrProviderRegistryPort asrProviderRegistryPort;

	/** Embedding Provider 注册中心端口（重载 = 重建全部 EmbeddingModel 实例，测试 = 对文本 embed 一次） */
	private final EmbeddingProviderRegistryPort embeddingProviderRegistryPort;

	public AdminApplicationService(ModelRegistry modelRegistry, AgentRegistry agentRegistry,
			SkillRegistry skillRegistry, ToolRegistry toolRegistry, RuleFileProvider ruleFileProvider,
			YuemoMdProvider yuemoMdProvider, ChatSettingsProvider chatSettingsProvider,
			TtsSettingsProvider ttsSettingsProvider, AsrSettingsProvider asrSettingsProvider,
			EmbeddingSettingsProvider embeddingSettingsProvider, TtsTextSink ttsTextSink,
			SystemVoicePort systemVoicePort, BusinessConfigPort businessConfigPort,
			WorkspaceRepository workspaceRepository, SandboxStatusPort sandboxStatusPort,
			ObjectStorageConfigPort objectStorageConfigPort, TtsProviderRegistryPort ttsProviderRegistryPort,
			AsrProviderRegistryPort asrProviderRegistryPort,
			EmbeddingProviderRegistryPort embeddingProviderRegistryPort) {
		this.modelRegistry = modelRegistry;
		this.agentRegistry = agentRegistry;
		this.skillRegistry = skillRegistry;
		this.toolRegistry = toolRegistry;
		this.ruleFileProvider = ruleFileProvider;
		this.yuemoMdProvider = yuemoMdProvider;
		this.chatSettingsProvider = chatSettingsProvider;
		this.ttsSettingsProvider = ttsSettingsProvider;
		this.asrSettingsProvider = asrSettingsProvider;
		this.embeddingSettingsProvider = embeddingSettingsProvider;
		this.ttsTextSink = ttsTextSink;
		this.systemVoicePort = systemVoicePort;
		this.businessConfigPort = businessConfigPort;
		this.workspaceRepository = workspaceRepository;
		this.sandboxStatusPort = sandboxStatusPort;
		this.objectStorageConfigPort = objectStorageConfigPort;
		this.ttsProviderRegistryPort = ttsProviderRegistryPort;
		this.asrProviderRegistryPort = asrProviderRegistryPort;
		this.embeddingProviderRegistryPort = embeddingProviderRegistryPort;
	}

	/** 重载模型配置（ChatModel + ChatClient 全部重建） */
	public void reloadModels() {
		modelRegistry.reload();
	}

	/** 重载 Agent 定义（内置 + 用户级 + 清空项目级缓存） */
	public void reloadAgents() {
		agentRegistry.reload();
	}

	/** 重载 Skill 定义（内置 + 用户级 + 清空项目级缓存） */
	public void reloadSkills() {
		skillRegistry.reload();
	}

	/** 重载工具描述与 Schema（清空缓存，下次调用时重新读取配置文件） */
	public void reloadTools() {
		toolRegistry.reload();
	}

	/** 重载规则定义（全局重新读盘 + 清空所有项目级缓存，对齐 Skills/Agents 两步刷新） */
	public void reloadRules() {
		ruleFileProvider.reload();
	}

	/** 重载 Yuemo.md（全局重新读盘 + 清空所有项目级缓存） */
	public void reloadYuemoMd() {
		yuemoMdProvider.reload();
	}

	/** 重载 TTS Provider（重建全部 TtsProvider 实例，让手动编辑 settings.json 的新配置生效） */
	public void reloadTts() {
		ttsProviderRegistryPort.reload();
	}

	/** 重载 ASR Provider（重建全部 AsrProvider 实例，让手动编辑 settings.json 的新配置生效） */
	public void reloadAsr() {
		asrProviderRegistryPort.reload();
	}

	/** 重载 Embedding Provider（重建全部 EmbeddingModel 实例，让手动编辑 settings.json 的新配置生效） */
	public void reloadEmbedding() {
		embeddingProviderRegistryPort.reload();
	}

	// ============ 按段 ChatSettings 读写 ============

	/**
	 * 获取指定段的生效值。
	 * <p>
	 * 按段返回不同类型：
	 * </p>
	 * <ul>
	 * <li>{@code APPEARANCE} → {@code String}（theme，取 settings.json 覆盖项）</li>
	 * <li>{@code WORKSPACES} → {@code List<String>}（trustedWorkspaces，取 settings.json
	 * 覆盖项）</li>
	 * <li>{@code MODEL} → {@link ModelSegmentValue}（defaultModel + defaultAgent +
	 * providers，取 settings.json 覆盖项）</li>
	 * <li>{@code TTS} → {@link TtsSegmentValue}（enabled + defaultModel + providers +
	 * bufferSizeChars，取 settings.json 覆盖项）</li>
	 * <li>{@code ASR} → {@link AsrSegmentValue}（enabled + defaultModel + providers， 取
	 * settings.json 覆盖项）</li>
	 * <li>{@code EMBEDDING} → {@link EmbeddingSegmentValue}（providers，取 settings.json
	 * 覆盖项；无 defaultModel）</li>
	 * <li>{@code CHAT}/{@code WEB}/{@code TOOLS}/{@code MCP}/{@code AGENTS} → 对应 section
	 * record（取 {@link BusinessConfigPort#current()} 合并后的生效快照）</li>
	 * </ul>
	 * @param segment 配置功能段
	 * @return 段值（类型按段不同，Controller 按段强类型化序列化）
	 */
	public Object getSegment(ConfigSegment segment) {
		return switch (segment) {
			case APPEARANCE -> chatSettingsProvider.load().theme();
			case WORKSPACES -> chatSettingsProvider.load().trustedWorkspaces();
			case MODEL -> ModelSegmentValue.from(chatSettingsProvider.load());
			case TTS -> TtsSegmentValue.from(ttsSettingsProvider.load());
			case ASR -> AsrSegmentValue.from(asrSettingsProvider.load());
			case EMBEDDING -> EmbeddingSegmentValue.from(embeddingSettingsProvider.load());
			case CHAT -> businessConfigPort.current().chat();
			case WEB -> businessConfigPort.current().tools().web();
			case TOOLS -> businessConfigPort.current().tools();
			case MCP -> businessConfigPort.current().mcp();
			case AGENTS -> businessConfigPort.current().agents();
			case MEMORY -> businessConfigPort.current().memory();
		};
	}

	/**
	 * 获取指定段的 FieldMeta 元数据（渲染与校验规则）。
	 * <p>
	 * model/workspaces 段无标量字段元数据，返回空列表；其他段按 {@link ConfigSegment#metadataGroup()} 过滤。
	 * </p>
	 * @param segment 配置功能段
	 * @return 该段的字段元数据列表（model/workspaces 段为空列表）
	 */
	public List<FieldMeta> listSegmentMetadata(ConfigSegment segment) {
		if (!segment.hasMetadata()) {
			return List.of();
		}
		return chatSettingsProvider.listFieldMetadata()
			.stream()
			.filter(m -> segment.metadataGroup().equals(m.group()))
			.toList();
	}

	/**
	 * PATCH 指定段并立即生效。
	 * <p>
	 * 委派 {@link BusinessConfigPort#patchSegment(ConfigSegment, Map)}：写盘 + 按段校验 + 重新合并 +
	 * 按段发副作用事件（model→ModelConfigChangedEvent，tts→TtsConfigChangedEvent，
	 * asr→AsrConfigChangedEvent，chat→ChatConfigChangedEvent，mcp→McpConfigChangedEvent）。
	 * 写盘与副作用完成后返回该段的新生效值。
	 * </p>
	 * @param segment 配置功能段
	 * @param patches 字段路径→值（相对段根，如 {@code "ask.timeoutSeconds"} 而非
	 * {@code "chat.ask.timeoutSeconds"}）， null 值表示删除该字段回退 yml 默认
	 * @return 该段的新生效值（类型同 {@link #getSegment(ConfigSegment)}）
	 * @throws IllegalArgumentException 校验失败（越界/非法枚举；MEMORY 段还包括嵌入模型未选择/探活不可用）， 全局异常处理器翻译为
	 * 400，写盘不执行（配置不生效）
	 */
	public Object patchSegment(ConfigSegment segment, Map<String, Object> patches) {
		if (segment == ConfigSegment.MEMORY) {
			validateMemoryEmbedding(patches);
		}
		businessConfigPort.patchSegment(segment, patches);
		return getSegment(segment);
	}

	/** 记忆段嵌入模型探活文本（embed 一次即可验证模型存在、配置有效与网络连通） */
	private static final String EMBEDDING_PROBE_TEXT = "ping";

	/**
	 * 记忆段写盘前校验：合并 patches 后若记忆开关开启，嵌入模型必须已选择且探活可用。
	 * <p>
	 * 校验失败抛 {@link IllegalArgumentException}（全局异常处理器翻译为 400 + 原因），
	 * {@code businessConfigPort.patchSegment} 不执行（不写盘），保证「嵌入模型不可用则配置不生效」。 探活委派
	 * {@link EmbeddingProviderRegistryPort#testEmbedding}：所选 provider/model 不存在或 embed
	 * 失败均抛异常。记忆关闭（合并后 enabled=false）时无嵌入模型约束。
	 * </p>
	 * @param patches 相对 memory 段根的字段补丁（enabled/embeddingModel 可能缺席，缺席取当前快照值合并判断）
	 */
	private void validateMemoryEmbedding(Map<String, Object> patches) {
		ChatSettings.MemorySection memory = businessConfigPort.current().memory();
		if (!resolvePatchedEnabled(patches, memory)) {
			return;
		}
		// 文档型范式（合并后 storageMode=document）无需 embedding 模型，直接跳过 embedding 校验
		if (resolvePatchedStorageMode(patches, memory) == MemoryStorageMode.DOCUMENT) {
			return;
		}
		ModelSelector selector = resolvePatchedSelector(patches, memory);
		if (selector == null) {
			throw new IllegalArgumentException("记忆开关开启前必须选择嵌入模型：请先在「记忆配置」中选择嵌入模型的 Provider 与模型");
		}
		try {
			embeddingProviderRegistryPort.testEmbedding(selector.provider(), selector.model(), EMBEDDING_PROBE_TEXT);
		}
		catch (RuntimeException e) {
			throw new IllegalArgumentException("嵌入模型不可用，记忆配置未保存：" + e.getMessage(), e);
		}
	}

	/**
	 * 解析合并后的记忆开关状态。
	 * <p>
	 * patches 未含 {@code enabled} 时取当前快照值（如仅改 storePath 的保存也受约束）； 显式传 null 表示删除覆盖回退 yml
	 * 默认（memory.enabled 默认 false）。
	 * </p>
	 */
	private boolean resolvePatchedEnabled(Map<String, Object> patches, ChatSettings.MemorySection memory) {
		if (!patches.containsKey("enabled")) {
			return memory != null && memory.enabled();
		}
		return patches.get("enabled") instanceof Boolean b && b;
	}

	/**
	 * 解析合并后的存储范式（storageMode）。
	 * <p>
	 * patches 含 {@code storageMode} 时用 patches 值（非法值由 {@link MemoryStorageMode#fromCode}
	 * 抛异常
	 * fail-fast）；否则取当前快照值；两者都为空时默认向量范式（{@link MemoryStorageMode#VECTOR}），与仓储路由默认范式保持一致。
	 * </p>
	 */
	private MemoryStorageMode resolvePatchedStorageMode(Map<String, Object> patches,
			ChatSettings.MemorySection memory) {
		if (patches.containsKey("storageMode")) {
			Object raw = patches.get("storageMode");
			if (raw == null) {
				return MemoryStorageMode.VECTOR; // null 表示删除字段，回退默认向量范式
			}
			return MemoryStorageMode.fromCode(String.valueOf(raw));
		}
		MemoryStorageMode current = memory != null ? memory.storageMode() : null;
		return current != null ? current : MemoryStorageMode.VECTOR;
	}

	/**
	 * 解析合并后的嵌入模型选择。
	 * <p>
	 * patches 未含 {@code embeddingModel} 时取当前快照值；显式传 null 或 {provider, model} 不完整均视为未选择。
	 * </p>
	 */
	private ModelSelector resolvePatchedSelector(Map<String, Object> patches, ChatSettings.MemorySection memory) {
		if (!patches.containsKey("embeddingModel")) {
			return memory != null ? memory.embeddingModel() : null;
		}
		Object value = patches.get("embeddingModel");
		if (value instanceof Map<?, ?> map && map.get("provider") != null && map.get("model") != null) {
			return new ModelSelector(map.get("provider").toString(), map.get("model").toString());
		}
		return null;
	}

	// ============ 对象存储配置（设置页"存储"tab） ============

	/**
	 * 获取当前对象存储配置（providers 映射）。
	 * @return 对象存储配置快照，未配置时返回 empty
	 */
	public ObjectStorageSettings getStorageConfig() {
		return objectStorageConfigPort.current();
	}

	/**
	 * PATCH 对象存储配置段。
	 * <p>
	 * patches 的 key 相对 {@code objectStorage} 段根（如 {@code "providers"}、
	 * {@code "providers.minio.endpoint"}）。 写盘后由 {@code ObjectStorageSettingsLoader}
	 * 发布事件触发 {@code ObjectStorageRegistry.reload()}。
	 * </p>
	 * @param patches 字段路径→值
	 * @return 写盘后的新配置快照
	 */
	public ObjectStorageSettings patchStorageConfig(Map<String, Object> patches) {
		return objectStorageConfigPort.patchAndSave(patches);
	}

	// ============ TTS 测试（设置页"测试播放"按钮调用） ============

	/**
	 * 测试 TTS 合成（设置页"测试播放"按钮调用）。
	 * <p>
	 * 委派 {@link TtsTextSink#synthesize} 同步合成文本为音频字节，失败时抛
	 * {@link IllegalStateException}，由全局异常处理器翻译为 500 + error message。 走与 advisor 流式路径相同的
	 * {@code TtsStreamingService} 实现（包括切句逻辑），确保测试路径与生产路径一致。
	 * </p>
	 * @param text 待合成文本
	 * @param providerKey 指定 provider key；为 null 时使用 defaultModel.provider
	 * @param modelKey 指定模型 key；为 null 时使用 defaultModel.model
	 * @return 合成的音频字节
	 */
	public byte[] testTts(String text, String providerKey, String modelKey) {
		return ttsTextSink.synthesize(text, providerKey, modelKey);
	}

	/**
	 * 列出当前系统可用的「系统播报」TTS 音色名（设置页音色下拉枚举）。
	 * <p>
	 * 委派 {@link SystemVoicePort#listVoices()}（Windows→SAPI5、macOS→say），
	 * 供前端的「系统播报」模型音色字段以下拉方式选择，避免手填音色名与系统不匹配。
	 * </p>
	 * @return 音色名列表；不支持的系统或系统无音色时为空列表
	 */
	public List<String> listSystemVoices() {
		return systemVoicePort.listVoices();
	}

	/**
	 * 获取所有已配置 TTS provider 的环境自检结果（设置页展示"是否支持 + 原因 + 引导"）。
	 * <p>
	 * 委派 {@link TtsTextSink#checkAllSupport()}，让前端在测试播放前即可提示缺失的运行时依赖 （如 edge-tts 未安装）。
	 * </p>
	 * @return Map<providerKey, 自检结果>
	 */
	public Map<String, TtsProviderSupport> listTtsProviderSupport() {
		return ttsTextSink.checkAllSupport();
	}

	// ============ Embedding 测试（设置页"测试"按钮调用） ============

	/**
	 * 测试 Embedding 向量化（设置页"测试"按钮调用）。
	 * <p>
	 * 委派 {@link EmbeddingProviderRegistryPort#testEmbedding} 对测试文本 embed 一次， 返回向量维度、前 10
	 * 维分量 与耗时。失败（未配置 provider / 指定组合不存在 / embed 失败）时抛 {@link IllegalStateException}，
	 * 由全局异常处理器翻译为 500 + error message。
	 * </p>
	 * @param text 待向量化文本
	 * @param providerKey 指定 provider key；为 null 时使用 memory.embeddingModel 选择的
	 * provider，仍为空取第一个 provider
	 * @param modelKey 指定模型 key；为 null 时使用 memory.embeddingModel 选择的 model，仍为空取该 provider
	 * 第一个模型
	 * @return 测试结果（维度/前 {@link EmbeddingTestResult#SAMPLE_SIZE} 维分量/耗时）
	 */
	public EmbeddingTestResult testEmbedding(String text, String providerKey, String modelKey) {
		return embeddingProviderRegistryPort.testEmbedding(providerKey, modelKey, text);
	}

	// ============ Rules / Yuemo.md 查询 ============

	/**
	 * 列出指定 workspace 下生效的所有规则文件定义（全局级 + 项目级，全部叠加保留）。
	 * <p>
	 * 设置页"Rules"tab 通过此接口展示规则文件内容。无规则文件时返回空列表。 workspaceId 必须对应已注册的 Workspace，否则抛
	 * {@link IllegalArgumentException}（全局异常处理器返 400 BAD_REQUEST）。
	 * </p>
	 * @param workspaceId 工作区 ID；为 null 时仅返回全局级规则（不抛异常）
	 */
	public List<RuleDefinition> listRules(WorkspaceId workspaceId) {
		return ruleFileProvider.listRules(resolveWorkspaceOrThrow(workspaceId));
	}

	/**
	 * 列出指定 workspace 下生效的 Yuemo.md 内容（全局级 + 项目级，各自独立保留）。
	 * <p>
	 * 设置页"Yuemo.md"tab 通过此接口展示文件内容。无文件时返回空列表；仅全局存在时返回单元素列表； 两层都存在时返回双元素列表（全局在前，项目在后）。
	 * workspaceId 必须对应已注册的 Workspace，否则抛 {@link IllegalArgumentException}（全局异常处理器返 400
	 * BAD_REQUEST）。
	 * </p>
	 * @param workspaceId 工作区 ID；为 null 时仅返回全局级（不抛异常）
	 */
	public List<YuemoMdDefinition> listYuemoMd(WorkspaceId workspaceId) {
		return yuemoMdProvider.listYuemoMd(resolveWorkspaceOrThrow(workspaceId));
	}

	// ============ Agents / Skills / Tools 查询 ============

	/**
	 * 列出指定 workspace 下生效的 Agent 定义（内置 + 全局级 + 项目级，按 priority 覆盖合并）。
	 * <p>
	 * 设置页"Agents"tab 通过此接口展示 Agent 列表。 workspaceId 必须对应已注册的 Workspace，否则抛
	 * {@link IllegalArgumentException}（全局异常处理器返 400 BAD_REQUEST）。
	 * </p>
	 * @param includeHidden 是否包含 hidden Agent（设置页传 true，主列表传 false）
	 * @param workspaceId 工作区 ID；为 null 时仅返回内置+全局级（不抛异常）
	 */
	public List<AgentDefinition> listAgents(boolean includeHidden, WorkspaceId workspaceId) {
		List<AgentDefinition> agents = agentRegistry.listAgents(resolveWorkspaceOrThrow(workspaceId));
		// 放行主 Agent + 子 Agent：前端 SubagentBlock 需通过 agentCache 反查 subagent 的
		// displayName/avatar（与 MessageItem 的 main agent 显示机制一致），若仅放行 selectableAsPrimary
		// 则 mode=subagent 的 agent（如 explore/general）会被过滤，导致 subagent 显示回退到默认图标和内部名。
		return agents.stream()
			.filter(a -> includeHidden || a.selectableAsPrimary() || a.selectableAsSubagent())
			.toList();
	}

	/**
	 * 返回 Agent 定义模板（骨架字符串）。
	 * <p>
	 * 设置页"Agents"tab 通过此接口展示模板供用户参考如何手写 agent.md。 模板内容为
	 * {@link AgentDefinition#AGENT_TEMPLATE} 静态常量，含全字段示例与中文注释，无业务逻辑。
	 * </p>
	 */
	public String getAgentTemplate() {
		return AgentDefinition.AGENT_TEMPLATE;
	}

	/**
	 * 列出指定 workspace 下生效的 Skill 定义（内置 + 全局级 + 项目级，按 priority 覆盖合并）。
	 * <p>
	 * 设置页"Skills"tab 通过此接口展示 Skill 列表。 workspaceId 必须对应已注册的 Workspace，否则抛
	 * {@link IllegalArgumentException}（全局异常处理器返 400 BAD_REQUEST）。
	 * </p>
	 * @param workspaceId 工作区 ID；为 null 时仅返回内置+全局级（不抛异常）
	 */
	public List<SkillDefinition> listSkills(WorkspaceId workspaceId) {
		return skillRegistry.listAll(resolveWorkspaceOrThrow(workspaceId));
	}

	/**
	 * 列出所有已注册工具名（仅内置，无 workspace 维度）。
	 */
	public List<String> listTools() {
		return List.copyOf(toolRegistry.allToolNames());
	}

	/**
	 * 列出所有已注册工具的描述（内置 + MCP，内置 EMBEDDED、MCP GLOBAL）。
	 */
	public List<ToolDescription> listToolDescriptions() {
		return toolRegistry.listToolDescriptions();
	}

	/**
	 * 返回沙箱可用性状态（供设置页/状态栏展示）。
	 * <p>
	 * 委派 {@link SandboxStatusPort#status()}，由 infra 的沙箱管理器在启动时探测 Docker 可达性。
	 * </p>
	 */
	public SandboxStatusPort.SandboxStatus sandboxStatus() {
		return sandboxStatusPort.status();
	}

	/**
	 * 把 workspaceId 反查为 Workspace 聚合根。
	 * <p>
	 * workspaceId 为 null 时返回 null（port 内部会按"仅返回全局级"语义处理）；workspaceId 非空但找不到对应 Workspace
	 * 时抛 {@link IllegalArgumentException}，由全局异常处理器统一翻译为 HTTP 400。
	 * </p>
	 */
	private Workspace resolveWorkspaceOrThrow(WorkspaceId workspaceId) {
		if (workspaceId == null) {
			return null;
		}
		return workspaceRepository.findById(workspaceId)
			.orElseThrow(() -> new IllegalArgumentException("未找到 workspaceId 对应的已注册工作区: " + workspaceId));
	}

}
