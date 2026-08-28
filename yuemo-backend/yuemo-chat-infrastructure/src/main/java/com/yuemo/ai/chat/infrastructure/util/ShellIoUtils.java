package com.yuemo.ai.chat.infrastructure.util;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Shell 输出解码与清洗公共工具类。
 * <p>
 * 供 {@code AbstractShellExecutor}（Bash/PowerShell）与 {@code SkillShellExecutor}（Skill
 * 内嵌命令）共用， 保证所有 shell 类工具的输出处理行为一致：字节解码（BOM/UTF-8 严格验证/UTF-16 启发式/GBK 降级）+ ANSI 颜色码剥离。
 * </p>
 *
 * <p>
 * 编码策略（修复 Windows 中文系统乱码根因）：
 * </p>
 * <ol>
 * <li><b>BOM 检测</b>：UTF-16 LE/BE/UTF-8 BOM 优先识别，避免误判</li>
 * <li><b>严格 UTF-8 验证</b>：逐字节扫描，比 {@code CharsetDecoder.REPORT} 更严格，拦截更多 GBK 字节序列</li>
 * <li><b>无 BOM 的 UTF-16 LE/BE 启发式检测</b>：覆盖 wsl.exe/bash.exe 等 Windows 原生程序输出的宽字符</li>
 * <li><b>GBK 降级</b>：UTF-8/UTF-16 均失败时降级 GBK（兼容 Windows 中文系统原生工具）</li>
 * </ol>
 */
public final class ShellIoUtils {

	private ShellIoUtils() {
	}

	/**
	 * GBK 字符集（Windows 中文系统原生工具的常见输出编码）。
	 * <p>
	 * 用于 UTF-8 解码失败时的降级解码。通过 {@link Charset#forName(String)} 而非常量获取， 因为 JDK 标准字符集常量中不含
	 * GBK。
	 * </p>
	 */
	private static final Charset GBK_CHARSET = Charset.forName("GBK");

	/** ANSI CSI 转义序列正则（如 ESC[31;1m 红色粗体），用于剥离 shell 输出的颜色码。 */
	private static final Pattern ANSI_CSI_PATTERN = Pattern.compile("\u001B\\[[0-9;]*[A-Za-z]");

	/**
	 * 解码 shell 输出字节为字符串。
	 * @param bytes shell 输出的原始字节
	 * @return 解码并剥离 ANSI 后的字符串；bytes 为空时返回空串
	 */
	public static String decode(byte[] bytes) {
		if (bytes.length == 0) {
			return "";
		}
		// 1. UTF-16 LE BOM
		if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
			return stripAnsi(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE));
		}
		// 2. UTF-16 BE BOM
		if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
			return stripAnsi(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE));
		}
		// 3. UTF-8 BOM
		int offset = 0;
		if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
			offset = 3;
		}
		// 4. 严格 UTF-8 字节序列验证
		if (isValidUtf8(bytes, offset)) {
			return stripAnsi(new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8));
		}
		// 5. 无 BOM 的 UTF-16 LE/BE 启发式检测（仅在无 UTF-8 BOM 时检测）
		if (offset == 0) {
			if (looksLikeUtf16Le(bytes)) {
				return stripAnsi(new String(bytes, StandardCharsets.UTF_16LE));
			}
			if (looksLikeUtf16Be(bytes)) {
				return stripAnsi(new String(bytes, StandardCharsets.UTF_16BE));
			}
		}
		// 6. 降级 GBK
		return stripAnsi(new String(bytes, offset, bytes.length - offset, GBK_CHARSET));
	}

	/**
	 * 剥离 ANSI CSI 转义序列（如 ESC[31;1m），返回纯文本。
	 * @param s 已解码的 shell 输出字符串
	 * @return 剥离 ANSI 颜色码后的字符串
	 */
	public static String stripAnsi(String s) {
		return ANSI_CSI_PATTERN.matcher(s).replaceAll("");
	}

	/**
	 * 无 BOM 的 UTF-16 LE 启发式检测。判定条件：字节长度 ≥ 4 且为偶数，且 UTF-16 LE ASCII 字符对占比 ≥ 30%。
	 * @param bytes 待检测的字节数组
	 * @return true=判定为无 BOM UTF-16 LE
	 */
	private static boolean looksLikeUtf16Le(byte[] bytes) {
		if (bytes.length < 4 || (bytes.length & 1) != 0) {
			return false;
		}
		int totalPairs = bytes.length / 2;
		int asciiPairs = 0;
		for (int i = 0; i < bytes.length; i += 2) {
			int low = bytes[i] & 0xFF;
			int high = bytes[i + 1] & 0xFF;
			if (low >= 0x20 && low <= 0x7E && high == 0) {
				asciiPairs++;
			}
		}
		return asciiPairs * 10 >= totalPairs * 3;
	}

	/**
	 * 无 BOM 的 UTF-16 BE 启发式检测。判定条件与 LE 对称（高字节为 0，低字节为可打印 ASCII）。
	 * @param bytes 待检测的字节数组
	 * @return true=判定为无 BOM UTF-16 BE
	 */
	private static boolean looksLikeUtf16Be(byte[] bytes) {
		if (bytes.length < 4 || (bytes.length & 1) != 0) {
			return false;
		}
		int totalPairs = bytes.length / 2;
		int asciiPairs = 0;
		for (int i = 0; i < bytes.length; i += 2) {
			int high = bytes[i] & 0xFF;
			int low = bytes[i + 1] & 0xFF;
			if (high == 0 && low >= 0x20 && low <= 0x7E) {
				asciiPairs++;
			}
		}
		return asciiPairs * 10 >= totalPairs * 3;
	}

	/**
	 * 严格 UTF-8 字节序列验证（不依赖 CharsetDecoder）。逐字节验证续字节范围和 overlong 编码。
	 * @param bytes 待验证的字节数组
	 * @param offset 起始偏移（跳过 BOM）
	 * @return true=全部符合 UTF-8 编码规则
	 */
	private static boolean isValidUtf8(byte[] bytes, int offset) {
		int i = offset;
		while (i < bytes.length) {
			int b = bytes[i] & 0xFF;
			if (b < 0x80) {
				i++;
				continue;
			}
			int expectedLen;
			int secondByteMin;
			if (b < 0xC2) {
				return false;
			}
			else if (b < 0xE0) {
				expectedLen = 2;
				secondByteMin = 0x80;
			}
			else if (b < 0xF0) {
				expectedLen = 3;
				secondByteMin = (b == 0xE0) ? 0xA0 : 0x80;
			}
			else if (b < 0xF5) {
				expectedLen = 4;
				secondByteMin = (b == 0xF0) ? 0x90 : (b == 0xF4) ? 0x80 : 0x80;
			}
			else {
				return false;
			}
			if (i + expectedLen > bytes.length) {
				return false;
			}
			int second = bytes[i + 1] & 0xFF;
			if (second < secondByteMin || second > 0xBF) {
				return false;
			}
			for (int j = 2; j < expectedLen; j++) {
				int tail = bytes[i + j] & 0xFF;
				if (tail < 0x80 || tail > 0xBF) {
					return false;
				}
			}
			i += expectedLen;
		}
		return true;
	}

}