package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * PKCE（Proof Key for Code Exchange）工具类，实现 RFC 7636。
 *
 * <p>
 * 用于 OAuth 2.0 授权码流程中防御授权码拦截攻击：public client（如本地应用、SPA）无法安全保存
 * client_secret，PKCE 通过在授权请求时携带 code_challenge（verifier 的哈希）， 在 token 交换时携带
 * code_verifier（原始随机串），OAuth server 校验 {@code SHA256(verifier) == challenge} 后才颁发 token，
 * 确保只有发起授权的客户端能拿到 token。
 * </p>
 *
 * <p>
 * 算法（S256 方法，RFC 7636 §4.2）：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["SecureRandom 生成 64 字符 code_verifier"] --> B["授权请求携带 code_challenge = BASE64URL(SHA256(verifier))"]
 *     B --> C["OAuth server 记录 challenge"]
 *     C --> D["token 交换携带 code_verifier 原始串"]
 *     D --> E{"SHA256(verifier) == challenge?"}
 *     E -- 匹配 --> F["颁发 token"]
 *     E -- 不匹配 --> G["拒绝"]
 * ```
 * @formatter:on
 *
 * <p>
 * 本类为纯静态工具，无状态，线程安全。
 * </p>
 *
 * @see <a href="https://datatracker.ietf.org/doc/html/rfc7636">RFC 7636</a>
 */
public final class PkceUtil {

	/** RFC 7636 §4.1 允许的 code_verifier 字符集：[A-Z][a-z][0-9]-._~ */
	private static final char[] VERIFIER_CHARSET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
		.toCharArray();

	/** code_verifier 长度（建议 64 字符，落在 RFC 7636 §4.1 要求的 43-128 合法区间，熵约 380 bit） */
	private static final int VERIFIER_LENGTH = 64;

	/** code_challenge 方法：S256（SHA256 哈希 + BASE64URL 编码，RFC 7636 §4.3） */
	public static final String CHALLENGE_METHOD_S256 = "S256";

	private PkceUtil() {
	}

	/**
	 * 生成随机 code_verifier（RFC 7636 §4.1）。
	 * <p>
	 * 用 {@link SecureRandom} 从 [A-Z][a-z][0-9]-._~ 字符集中取 64 个字符。 64 字符落在 RFC 要求的 43-128
	 * 区间内，熵约 380 bit，足以抵御暴力枚举。
	 * </p>
	 * @return 64 字符随机 code_verifier
	 */
	public static String generateCodeVerifier() {
		SecureRandom random = new SecureRandom();
		char[] buf = new char[VERIFIER_LENGTH];
		for (int i = 0; i < VERIFIER_LENGTH; i++) {
			buf[i] = VERIFIER_CHARSET[random.nextInt(VERIFIER_CHARSET.length)];
		}
		return new String(buf);
	}

	/**
	 * 计算 code_challenge（RFC 7636 §4.2，S256 方法）。
	 * <p>
	 * {@code challenge = BASE64URL-ENCODE(SHA256(ASCII(verifier)))}，去除末尾 {@code =} 填充。
	 * SHA256 输出 32 字节，BASE64URL 无填充后恰好 43 字符。
	 * </p>
	 * @param verifier code_verifier 原始串（ASCII 字符集）
	 * @return 43 字符 code_challenge
	 */
	public static String computeCodeChallenge(String verifier) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest(verifier.getBytes(StandardCharsets.US_ASCII));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
		}
		catch (NoSuchAlgorithmException e) {
			// SHA-256 是 JDK 标准算法（SUN provider），必然存在；若缺失说明 JVM 损坏，不可恢复
			throw new IllegalStateException("SHA-256 算法不可用", e);
		}
	}

}
