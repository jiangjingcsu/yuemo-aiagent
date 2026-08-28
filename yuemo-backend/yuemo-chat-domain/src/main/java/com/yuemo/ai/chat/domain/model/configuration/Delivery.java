package com.yuemo.ai.chat.domain.model.configuration;

/**
 * 多模态附件的投递方式（集成对象存储 provider 选择）。
 * <p>
 * 由 {@code mode} 决定是否经对象存储上传：
 * <ul>
 * <li>{@code url}：经对象存储上传后传递公网直链（用 {@code provider} 指定的后端）</li>
 * <li>{@code base64}：直接 base64 编码推送，不经对象存储</li>
 * </ul>
 * {@code provider} 为对象存储 provider key（仅 {@code mode=url} 时有意义）；为空时由对象存储注册表 回退到第一个已配置的
 * provider。
 * </p>
 *
 * @param mode 投递方式（"url" 或 "base64"），null/空白时默认 "url"
 * @param provider 对象存储 provider key（可为 null，mode=base64 时忽略）
 */
public record Delivery(String mode, String provider) {

	/** url 投递：经对象存储上传后传公网直链 */
	public static final String MODE_URL = "url";

	/** base64 投递：不经对象存储，直接编码推送 */
	public static final String MODE_BASE64 = "base64";

	/** 默认投递方式：url */
	public static final String DEFAULT_MODE = MODE_URL;

	public Delivery {
		// mode 为 null/空白时默认 url（配置加载阶段的归一化，非运行时空判断）
		if (mode == null || mode.isBlank()) {
			mode = DEFAULT_MODE;
		}
		if (!MODE_URL.equals(mode) && !MODE_BASE64.equals(mode)) {
			throw new IllegalArgumentException("delivery.mode 仅支持 url/base64，实际: " + mode);
		}
		// provider 空白归一为 null
		if (provider != null && provider.isBlank()) {
			provider = null;
		}
	}

	/** 是否 base64 投递（不经对象存储） */
	public boolean isBase64() {
		return MODE_BASE64.equals(mode);
	}
}