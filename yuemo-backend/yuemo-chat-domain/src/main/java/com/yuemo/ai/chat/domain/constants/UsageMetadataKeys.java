package com.yuemo.ai.chat.domain.constants;

/**
 * LLM 消息 metadata 中透传完整 token 用量明细的 key 约定。
 * <p>
 * 流式链路中 Spring AI 的 {@code MessageAggregator} 聚合 chunk 时会丢弃 usage 的
 * cacheRead/cacheWrite/reasoning 明细（仅保留 prompt/completion/total），故由
 * {@code YuemoOpenAiChatModel} 在流式 chunk 的 assistant 消息 metadata 中以本类 key 携带明细， 经
 * MessageAggregator 的 metadata putAll 合并保留，供 {@code StepMetadataExtractor} 聚合后读取。 key 为
 * yuemo 内部协议常量，不暴露给 yml 外部配置。
 * </p>
 */
public final class UsageMetadataKeys {

	/** 缓存读取 token 数（对应 provider 的 cached_tokens / prompt_cache_hit_tokens） */
	public static final String CACHE_READ = "usage.cacheRead";

	/** 缓存写入 token 数（对应 DeepSeek 的 prompt_cache_miss_tokens） */
	public static final String CACHE_WRITE = "usage.cacheWrite";

	/** 推理 token 数（对应 completion_tokens_details.reasoning_tokens） */
	public static final String REASONING = "usage.reasoning";

	private UsageMetadataKeys() {
		// 工具类，禁止实例化
	}

}
