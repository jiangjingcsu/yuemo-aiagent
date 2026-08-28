package com.yuemo.ai.chat.domain.model.channel.lark;

import java.util.Optional;

/**
 * {@code /yuemo} 通用命令解析（领域规则/协议）。
 * <p>
 * 以软件名 {@code /yuemo} 作为飞书会话唯一指令入口，避免与其它机器人常见的 {@code /switch}、{@code /bind} 等指令冲突。
 * 按是否携带参数分为两种语义：
 * </p>
 * <ul>
 * <li><b>无参数（{@code /yuemo}）</b>：智能入口 —— 会话未绑定任何项目时应用层推送绑定引导卡，已绑定时推送切换卡。</li>
 * <li><b>带参数（{@code /yuemo <项目目录>}）</b>：把当前会话直接绑定到指定项目目录（快捷绑定，目录存在性校验由应用层处理）。</li>
 * </ul>
 * 本类只负责识别「这条文本是不是 /yuemo 指令、参数是什么」，不包含文件系统 IO。
 *
 * <p>
 * 协议解析流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["text"] --> B{"trim 后是 /yuemo 或 /yuemo <目录>?"}
 *     B -- 否 --> R1["非指令(按 prompt 处理)"]
 *     B -- 是 --> C{"带非空参数?"}
 *     C -- 否 --> R2["无参: 通用卡片(绑定引导/切换)"]
 *     C -- 是 --> D["去引号去空白取目录串"]
 *     D --> R3["带参: 应用层直接绑定该目录"]
 * ```
 * @formatter:on
 */
public final class LarkSwitchCommand {

	/** 通用指令文本：「/yuemo」（无参数，精确匹配）。 */
	public static final String COMMAND = "/yuemo";

	/** 带参前缀：「/yuemo <项目目录>」（前缀匹配，纯空白参数不算指令）。 */
	public static final String PREFIX = "/yuemo ";

	private LarkSwitchCommand() {
	}

	/**
	 * 是否为「/yuemo」指令（trim 后无参精确匹配或带参前缀匹配，大小写不敏感）。
	 * @param text 入站消息文本
	 * @return true 表示命中通用指令（含参或不含参）
	 */
	public static boolean isCommand(String text) {
		if (text == null) {
			return false;
		}
		String trimmed = text.trim();
		return COMMAND.equalsIgnoreCase(trimmed) || trimmed.toLowerCase().startsWith(PREFIX);
	}

	/**
	 * 解析带参绑定指令的目录参数（去引号后非空时返回）。
	 * <p>
	 * 无参（{@code /yuemo}）或参数空白时返回 {@link Optional#empty()}，由应用层走通用卡片分支。
	 * </p>
	 * @param text 入站消息文本
	 * @return 原始目录串（未校验存在性、未规范化）；非指令或无参数时返回 {@link Optional#empty()}
	 */
	public static Optional<String> parseArgument(String text) {
		if (text == null) {
			return Optional.empty();
		}
		String trimmed = text.trim();
		if (!trimmed.toLowerCase().startsWith(PREFIX)) {
			return Optional.empty();
		}
		String raw = trimmed.substring(PREFIX.length()).trim().replace("\"", "").replace("'", "");
		return raw.isBlank() ? Optional.empty() : Optional.of(raw);
	}

}
