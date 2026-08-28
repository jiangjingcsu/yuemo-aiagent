package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import com.yuemo.ai.chat.domain.port.gateway.TokenEstimatorPort;

import org.springframework.stereotype.Component;

/**
 * Token 估算器（字符数启发式）。
 * <p>
 * 不调用模型 tokenizer，用字符数乘固定系数估算 token。 零额外开销、零依赖，误差 ±20%，足够做压缩阈值判断和 recent 选取。
 * </p>
 * <p>
 * 实现 {@link TokenEstimatorPort} 接口，统一 domain/infra 层 token 估算口径。 通过 {@link #INSTANCE}
 * 单例引用，供 infra 层组件（SpringAiContextCompactor）直接使用； 同时标注 {@link Component} 作为 Spring Bean
 * 注入到 domain 层组件（CompactionEngine），统一 token 估算口径。
 * </p>
 * <p>
 * ponytail: 天花板是 ±20% 误差（中文标点、混合语言场景偏差更大）。 后续可升级为 provider tokenizer（jtokkit/anthropic
 * SDK）， 替换 {@link #estimate(String)} 实现即可，调用方无需改动。
 * </p>
 */
@Component
public final class TokenEstimator implements TokenEstimatorPort {

	/** 无状态单例，供 infra 层组件直接引用 */
	public static final TokenEstimator INSTANCE = new TokenEstimator();

	/** 中文字符每 token 约 1.5 字（保守取值，略低估以提前触发压缩） */
	private static final double CJK_CHARS_PER_TOKEN = 1.5;

	/** 英文字符每 token 约 4 字符（含空格标点） */
	private static final double LATIN_CHARS_PER_TOKEN = 4.0;

	// ponytail: 构造器 package-private 而非 private，让 @Component 被 Spring 反射实例化（无状态，单例约束弱化可接受）
	TokenEstimator() {
	}

	/**
	 * 估算文本的 token 数。
	 * <p>
	 * 区分 CJK 字符与拉丁字符，分别按不同系数估算后取和。 CJK 判定覆盖中日韩统一表意文字范围。
	 * </p>
	 * @param text 文本，null 返回 0
	 * @return 估算 token 数
	 */
	@Override
	public long estimate(String text) {
		if (text == null || text.isEmpty()) {
			return 0;
		}
		int cjkCount = 0;
		int latinCount = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (isCjk(c)) {
				cjkCount++;
			}
			else {
				latinCount++;
			}
		}
		// CJK 与拉丁字符分别估算后取和（保守策略，倾向多算以提前触发压缩）
		long cjkTokens = Math.round(cjkCount / CJK_CHARS_PER_TOKEN);
		long latinTokens = Math.round(latinCount / LATIN_CHARS_PER_TOKEN);
		return cjkTokens + latinTokens;
	}

	/** 判断字符是否为 CJK 统一表意文字 */
	private static boolean isCjk(char c) {
		return (c >= '\u4E00' && c <= '\u9FFF') // CJK 统一表意文字
				|| (c >= '\u3400' && c <= '\u4DBF') // CJK 扩展 A
				|| (c >= '\uF900' && c <= '\uFAFF'); // CJK 兼容表意文字
	}

}
