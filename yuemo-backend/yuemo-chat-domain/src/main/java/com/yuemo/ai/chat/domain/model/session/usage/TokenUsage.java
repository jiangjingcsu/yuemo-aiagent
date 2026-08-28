package com.yuemo.ai.chat.domain.model.session.usage;

/**
 * Token 用量值对象。
 * <p>
 * 记录一次 LLM 调用的 token 消耗明细，包含输入/输出/推理 token 数量及缓存命中情况。
 * </p>
 *
 * @param input 输入 token 数
 * @param output 输出 token 数
 * @param reasoning 推理 token 数（部分模型支持）
 * @param cache 缓存用量
 */
public record TokenUsage(long input, long output, long reasoning, CacheUsage cache) {

	/**
	 * 缓存用量值对象。
	 *
	 * @param read 缓存读取 token 数
	 * @param write 缓存写入 token 数
	 */
	public record CacheUsage(long read, long write) {
	}

	/**
	 * 从 LLM provider 的原始 Usage 数据估算 token 用量。
	 * <p>
	 * reasoning tokens 按字段存在性回退：优先采用 provider 显式上报的推理 token（
	 * {@code completion_tokens_details.reasoning_tokens}，OpenAI / DeepSeek 均上报）； 缺失时才回退
	 * total - input - output 估算（仅适用于 total 不含推理 token 的兼容 provider）。 注意：DeepSeek / OpenAI
	 * 的 total 已包含推理 token（total == prompt + completion 且 completion 含推理）， 差值估算对它们恒为
	 * 0，必须依赖显式字段。
	 * </p>
	 * @param input 输入 token 数（可 null）
	 * @param output 输出 token 数（可 null）
	 * @param total 总 token 数（可 null）
	 * @param cacheRead 缓存读取 token 数（可 null）
	 * @param cacheWrite 缓存写入 token 数（可 null）
	 * @param reasoning 推理 token 数（可 null，provider 未显式上报时为 null）
	 * @return TokenUsage 实例，若 input 和 output 均为 null 则返回 null
	 */
	public static TokenUsage estimate(Long input, Long output, Long total, Long cacheRead, Long cacheWrite,
			Long reasoning) {
		if (input == null && output == null) {
			return null;
		}
		long in = input != null ? input : 0;
		long out = output != null ? output : 0;
		long reason = reasoning != null ? reasoning : (total != null && total > in + out ? total - in - out : 0);
		long cRead = cacheRead != null ? cacheRead : 0;
		long cWrite = cacheWrite != null ? cacheWrite : 0;
		return new TokenUsage(in, out, reason, new CacheUsage(cRead, cWrite));
	}

	/**
	 * 累加两份 Token 用量（用于多 step turn 的用量汇总）。
	 * @param other 另一份用量，null 视为 0
	 * @return 累加后的新实例
	 */
	public TokenUsage add(TokenUsage other) {
		if (other == null) {
			return this;
		}
		long cRead = (this.cache == null ? 0 : this.cache.read()) + (other.cache == null ? 0 : other.cache.read());
		long cWrite = (this.cache == null ? 0 : this.cache.write()) + (other.cache == null ? 0 : other.cache.write());
		return new TokenUsage(this.input + other.input, this.output + other.output, this.reasoning + other.reasoning,
				new CacheUsage(cRead, cWrite));
	}

}
