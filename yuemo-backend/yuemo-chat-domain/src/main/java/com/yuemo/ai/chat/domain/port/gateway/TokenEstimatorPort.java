package com.yuemo.ai.chat.domain.port.gateway;

/**
 * Token 估算器端口（domain 层接口，由 infra 层实现）。
 * <p>
 * 统一所有 token 估算口径，消除 domain/infra 双口径不一致问题。 infra 层实现采用 CJK 感知算法（CJK/1.5 +
 * Latin/4.0），保守策略倾向多算以提前触发压缩。
 * </p>
 */
public interface TokenEstimatorPort {

	/**
	 * 估算文本的 token 数。
	 * @param text 文本，null 返回 0
	 * @return 估算 token 数
	 */
	long estimate(String text);

}
