package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 确定性的 agent() 调用 key 生成器（对齐 Claude Code 的 {@code agentCallKey}）。
 * <p>
 * key = {@code sha256(prompt + "\n" + canonicalizedOpts)}。opts 先经
 * {@link #canonicalize(Object)} 稳定化 —— 键按字典序排序、值类型归一 —— 保证 <b>语义相同的调用永远得到相同 key</b>，这是
 * journal 回放能否命中的前提。
 * </p>
 *
 * <p>
 * <b>调用方职责</b>：仅展示用途的字段（label / phase 等）必须在传入前剔除， 否则展示字段的时变性会破坏 key 稳定性（对齐 Claude Code 的
 * canonicalParams 语义）。
 * </p>
 *
 * <p>
 * <b>支持的数值类型</b>：整型（Integer/Long/Short/Byte）按整数输出；浮点（Double/Float）若 恰好是整数值按整数输出（避免 JSON
 * 解析 1 与 1.0 产生不同 key 的不确定性），否则原样输出。 其他 Number 子类（BigDecimal 等）按 toString 输出 ——
 * 调用方应避免这类不稳定输入。
 * </p>
 */
public final class WorkflowJournalKey {

	private WorkflowJournalKey() {
	}

	/**
	 * 计算一次 agent() 调用的确定性 key。
	 * @param prompt 传给子代理的 prompt
	 * @param opts 调用参数（已剔除 label/phase 等仅展示字段）
	 * @return 64 位小写十六进制 sha256 摘要
	 * @throws IllegalArgumentException opts 包含不受支持的值类型（如自定义对象）时抛出
	 */
	public static String commit(String prompt, Map<String, Object> opts) {
		String canonicalOpts = canonicalize(opts);
		return sha256(prompt + "\n" + canonicalOpts);
	}

	/**
	 * 序列化并归一化一个值，输出稳定、可复现的紧凑表示。
	 * <ul>
	 * <li>null → {@code null}</li>
	 * <li>String → 双引号包裹的转义形式</li>
	 * <li>Boolean / Number → 归一化后的字符串</li>
	 * <li>Map → 键按字典序排列的 {@code {k:v,...}}</li>
	 * <li>List → 保序的 {@code [v,...]}</li>
	 * </ul>
	 */
	static String canonicalize(Object value) {
		if (value == null) {
			return "null";
		}
		if (value instanceof String s) {
			return "\"" + escape(s) + "\"";
		}
		if (value instanceof Boolean || value instanceof Number) {
			return formatNumberOrBoolean(value);
		}
		if (value instanceof Map<?, ?> map) {
			return map.entrySet()
				.stream()
				.sorted(Comparator.comparing(e -> String.valueOf(e.getKey())))
				.map(e -> "\"" + escape(String.valueOf(e.getKey())) + "\":" + canonicalize(e.getValue()))
				.collect(Collectors.joining(",", "{", "}"));
		}
		if (value instanceof List<?> list) {
			return list.stream().map(WorkflowJournalKey::canonicalize).collect(Collectors.joining(",", "[", "]"));
		}
		throw new IllegalArgumentException("workflow agent() 的 opts 不支持值类型 " + value.getClass().getName()
				+ "（仅支持 String/Number/Boolean/null/Map/List）");
	}

	private static String formatNumberOrBoolean(Object value) {
		if (value instanceof Double d && d == Math.floor(d) && !d.isInfinite()) {
			return String.valueOf(d.longValue());
		}
		if (value instanceof Float f && f == Math.floor(f) && !f.isInfinite()) {
			return String.valueOf(f.longValue());
		}
		return String.valueOf(value);
	}

	private static String escape(String s) {
		return s.replace("\\", "\\\\").replace("\"", "\\\"");
	}

	private static String sha256(String input) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException e) {
			// SHA-256 由 JDK 保证存在；缺失即快速失败暴露环境问题
			throw new IllegalStateException("SHA-256 算法不可用", e);
		}
	}

}