package com.yuemo.ai.chat.infrastructure.ai.mcp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PkceUtil} 单元测试。
 *
 * <p>
 * 覆盖 spec Task 8 验证点「PKCE 参数生成」，并使用 RFC 7636 附录 B 的标准示例 verifier 验证 code_challenge
 * 计算的正确性（与算法规范严格对齐）。
 * </p>
 */
class PkceUtilTest {

	@Test
	@DisplayName("generateCodeVerifier 长度落在 43-128 合法区间且字符集合法")
	void generateCodeVerifier_lengthAndCharset() {
		String verifier = PkceUtil.generateCodeVerifier();

		// 建议长度 64
		assertThat(verifier).hasSize(64);
		// RFC 7636 §4.1 字符集 [A-Z][a-z][0-9]-._~，长度区间 43-128
		assertThat(verifier).matches("[A-Za-z0-9-._~]{43,128}");
	}

	@Test
	@DisplayName("generateCodeVerifier 两次生成不同（随机性）")
	void generateCodeVerifier_randomness() {
		String v1 = PkceUtil.generateCodeVerifier();
		String v2 = PkceUtil.generateCodeVerifier();

		assertThat(v1).isNotEqualTo(v2);
	}

	@Test
	@DisplayName("computeCodeChallenge 返回 43 字符（SHA256=32字节→BASE64URL无填充=43字符）")
	void computeCodeChallenge_lengthAndCharset() {
		String verifier = PkceUtil.generateCodeVerifier();
		String challenge = PkceUtil.computeCodeChallenge(verifier);

		// SHA256 输出 32 字节，BASE64URL 无填充后恰好 43 字符
		assertThat(challenge).hasSize(43);
		// BASE64URL 字符集（含 - 和 _，无 = 填充）
		assertThat(challenge).matches("[A-Za-z0-9_-]{43}");
	}

	@Test
	@DisplayName("computeCodeChallenge 与 RFC 7636 附录 B 示例一致")
	void computeCodeChallenge_rfc7636AppendixB() {
		// RFC 7636 Appendix B 的标准示例 verifier
		String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
		// RFC 7636 Appendix B 给出的对应 code_challenge
		String expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

		String actualChallenge = PkceUtil.computeCodeChallenge(verifier);

		assertThat(actualChallenge).isEqualTo(expectedChallenge);
	}

	@Test
	@DisplayName("同一 verifier 多次计算 challenge 结果一致（确定性）")
	void computeCodeChallenge_deterministic() {
		String verifier = PkceUtil.generateCodeVerifier();
		String c1 = PkceUtil.computeCodeChallenge(verifier);
		String c2 = PkceUtil.computeCodeChallenge(verifier);

		assertThat(c1).isEqualTo(c2);
	}

	@Test
	@DisplayName("不同 verifier 产生不同 challenge")
	void computeCodeChallenge_differentVerifiersProduceDifferentChallenges() {
		String v1 = PkceUtil.generateCodeVerifier();
		String v2 = PkceUtil.generateCodeVerifier();

		assertThat(PkceUtil.computeCodeChallenge(v1)).isNotEqualTo(PkceUtil.computeCodeChallenge(v2));
	}

}
