package com.yuemo.ai.chat.domain.model.configuration;

/**
 * 配置功能段枚举。
 * <p>
 * 按前端设置页可写 tab 划分 11 个段（含 TTS/ASR/EMBEDDING/WEB），每段对应一个 RESTful Controller 与一组
 * settings.json 字段。 用于 {@code BusinessConfigHolder.patchSegment} 拼接路径前缀、{@code ChatSettingsLoader}
 * 过滤校验元数据、 Controller 路由到对应 application 方法。
 * </p>
 * <p>
 * 三类字段语义：
 * </p>
 * <ul>
 * <li>{@code settingsPrefix}：settings.json 中的字段前缀（如 "chat."），顶层段为 ""。用于把相对段根的路径
 * （如 "ask.timeoutSeconds"）拼接为完整路径（"chat.ask.timeoutSeconds"）。</li>
 * <li>{@code segmentPath}：URL 路径段名（如 "chat"），用于 {@code /api/config/{segmentPath}} 路由。</li>
 * <li>{@code metadataGroup}：FieldMeta 的 group 名，用于按段过滤校验元数据。model/workspaces 段无标量字段
 * 元数据，为 ""。</li>
 * </ul>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["Controller /api/config/{segmentPath}"] --> B["ConfigSegment.fromPath"]
 *     B --> C["patchSegment(segment, patches)"]
 *     C --> D["拼接 settingsPrefix + 相对路径"]
 *     D --> E["ChatSettingsProvider.patchSegmentAndSave"]
 * ```
 * @formatter:on
 */
public enum ConfigSegment {

	/** 外观段（theme 单字段，有 FieldMeta，group="appearance"） */
	APPEARANCE("", "appearance", "appearance"),
	/** 工作区段（trustedWorkspaces，List<String> 无标量元数据） */
	WORKSPACES("", "workspaces", ""),
	/**
	 * 模型段（providers + defaultModel + defaultAgent，复杂对象无标量元数据，settings.json 中位于 chatModels
	 * 下）
	 */
	MODEL("chatModels.", "model", ""),
	/**
	 * TTS 段（enabled/defaultModel/providers/bufferSizeChars，独立配置体系，settings.json 中位于
	 * ttsModels 下）
	 */
	TTS("ttsModels.", "tts", ""),
	/** ASR 段（enabled/defaultModel/providers，独立配置体系，settings.json 中位于 asrModels 下） */
	ASR("asrModels.", "asr", ""),
	/**
	 * Embedding 向量化段（defaultModel/providers，独立配置体系，settings.json 中位于 embeddingModels 下）。
	 * 无 yml 默认值，纯用户配置；provider 类型支持 openai（OpenAI 兼容）/ollama（本地）。
	 */
	EMBEDDING("embeddingModels.", "embedding", ""),
	/** 聊天业务段（ask/compaction/llmHttp/retry/turn/todo/debug/sse/event/prompt） */
	CHAT("chat.", "chat", "chat"),
	/**
	 * 网络工具段（web.search + web.fetch，独立 tab 配置 WebSearch/WebFetch 的 provider 与超时等）。
	 * settings.json 中位于 tools.web 下，metadataGroup="web"。
	 */
	WEB("tools.web.", "web", "web"),
	/**
	 * 工具段（bash/read/subagent/common/fileEdit/fileWrite/workflow/skill/report，web 已抽离到 WEB
	 * 段）
	 */
	TOOLS("tools.", "tools", "tools"),
	/** MCP 段（enabled/defaultTimeoutMs/defaultInitTimeoutMs/oauth） */
	MCP("mcp.", "mcp", "mcp"),
	/** Agent 全局配置段（defaultMaxSteps） */
	AGENTS("agents.", "agents", "agents"),
	/**
	 * 记忆模块配置段（enabled/storePath/maxExtractLength/lifecycle，settings.json 中位于 memory 下；
	 * embedding 已独立到 {@link #EMBEDDING} 段）
	 */
	MEMORY("memory.", "memory", "memory");

	private final String settingsPrefix;

	private final String segmentPath;

	private final String metadataGroup;

	ConfigSegment(String settingsPrefix, String segmentPath, String metadataGroup) {
		this.settingsPrefix = settingsPrefix;
		this.segmentPath = segmentPath;
		this.metadataGroup = metadataGroup;
	}

	/** settings.json 中的字段前缀（如 "chat."，顶层段为 ""） */
	public String settingsPrefix() {
		return settingsPrefix;
	}

	/** URL 路径段名（如 "chat"） */
	public String segmentPath() {
		return segmentPath;
	}

	/** FieldMeta 的 group 名（model/workspaces 段为 ""） */
	public String metadataGroup() {
		return metadataGroup;
	}

	/** 是否有 FieldMeta 元数据（model/workspaces 段无标量字段元数据） */
	public boolean hasMetadata() {
		return !metadataGroup.isEmpty();
	}

	/** 按 URL 路径段名反查 */
	public static ConfigSegment fromPath(String path) {
		for (ConfigSegment s : values()) {
			if (s.segmentPath.equals(path)) {
				return s;
			}
		}
		throw new IllegalArgumentException("未知配置段路径: " + path);
	}

}
