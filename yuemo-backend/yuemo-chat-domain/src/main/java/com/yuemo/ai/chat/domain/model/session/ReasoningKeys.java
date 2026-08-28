package com.yuemo.ai.chat.domain.model.session;

import java.util.List;
import java.util.Map;

/**
 * 推理内容键约定 —— 领域统一的推理元数据 key 解析与映射工具。
 * <p>
 * 目标：{@code ChatResponseProcessor} 用什么 key 从 {@code AssistantMessage} 的 metadata 解析出推理
 * 内容，就必须用同样的 key 在回传给 LLM 时写入（而非硬编码）。本工具集中定义：
 * </p>
 * <ul>
 * <li><b>候选解析键</b>（{@link #CANDIDATE_METADATA_KEYS}）—— 流式/非流式路径统一探测的 metadata
 * key，优先级从上到下</li>
 * <li><b>默认 metadata key</b>（{@link #DEFAULT_METADATA_KEY}）—— 老数据回归 / 手工关联推理内容但未记录 key
 * 时的兜底</li>
 * <li><b>metadata → wire 映射</b>（{@link #toWireKey}）—— metadata 中用驼峰存取、发送给 LLM 的 wire
 * 字段名</li>
 * </ul>
 * <p>
 * 全链路 key 贯通：metadata 解析得 key → {@code ReasoningEnded} 事件携带 → {@code MessageStore} 关联到
 * assistant 消息 {@code ChatContextMessage.reasoningKey} →
 * {@code ChatContextMessageConverter} 写入 metadata 用该 key → {@code YuemoOpenAiChatModel}
 * 探测该 key 并以 {@link #toWireKey} 的 wire 字段名回传，保证 「用什么 key 收，就用什么 key 推」。
 * </p>
 */
public final class ReasoningKeys {

	/** 候选解析键（metadata key），按优先级排列。 */
	public static final List<String> CANDIDATE_METADATA_KEYS = List.of("reasoningContent", "reasoning_content",
			"reasoning", "thinking");

	/** 无明确 key 时的默认 metadata key（老数据回归 / 手工关联兜底）。 */
	public static final String DEFAULT_METADATA_KEY = "reasoningContent";

	/** metadata key → wire key 映射（驼峰 metadata 需转为 snake_case wire 字段名，其余原样）。 */
	private static final Map<String, String> METADATA_TO_WIRE = Map.of(DEFAULT_METADATA_KEY, "reasoning_content");

	private ReasoningKeys() {
		// 工具类，禁止实例化
	}

	/**
	 * 探测首个命中的候选 metadata key。
	 * @param props metadata（{@code AssistantMessage.getMetadata()} 保证非 null）
	 * @return 命中的 metadata key；无命中返回 null
	 */
	public static String findMetadataKey(Map<String, Object> props) {
		if (props == null || props.isEmpty()) {
			return null;
		}
		for (String key : CANDIDATE_METADATA_KEYS) {
			if (props.containsKey(key) && props.get(key) != null) {
				return key;
			}
		}
		return null;
	}

	/**
	 * 从 metadata 解析推理内容（key + content 成对返回）。
	 * @param props metadata
	 * @return 包含命中的 metadata key 与推理内容；无命中时 key/content 均为 null
	 */
	public static ReasoningExtraction extract(Map<String, Object> props) {
		String key = findMetadataKey(props);
		if (key == null) {
			return ReasoningExtraction.empty();
		}
		Object value = props.get(key);
		return new ReasoningExtraction(key, value != null ? value.toString() : null);
	}

	/**
	 * 把 metadata key 归一化为非 null 的可用键（null 时回退默认 key）。
	 * @param key metadata key，可为 null
	 * @return 非 null 的 metadata key
	 */
	public static String resolveMetadataKey(String key) {
		return key != null && !key.isBlank() ? key : DEFAULT_METADATA_KEY;
	}

	/**
	 * metadata key → 发送给 LLM 的 wire 字段名；未知 key 原样返回。
	 * @param metadataKey metadata key（null 时返回 null）
	 * @return wire 字段名
	 */
	public static String toWireKey(String metadataKey) {
		if (metadataKey == null) {
			return null;
		}
		return METADATA_TO_WIRE.getOrDefault(metadataKey, metadataKey);
	}

	/**
	 * 推理解析结果（metadata key + 内容）。
	 *
	 * @param key 命中的 metadata key，可为 null
	 * @param content 推理内容，可为 null
	 */
	public record ReasoningExtraction(String key, String content) {

		private static final ReasoningExtraction EMPTY = new ReasoningExtraction(null, null);

		/** 空结果（无命中）。 */
		public static ReasoningExtraction empty() {
			return EMPTY;
		}

		/** 是否有推理内容（key 与 content 均为非 null 且内容非空）。 */
		public boolean hasContent() {
			return key != null && content != null && !content.isEmpty();
		}

	}

}