package com.yuemo.ai.chat.domain.model.session.identity;

/**
 * Identifier 子类的身份定义（前缀 + 类型名）。
 * <p>
 * 把"前缀"与"类型中文名"这对绑定的身份信息打包为一个值对象，子类只声明一次， 避免 prefix 与 typeName 分散传递、重复书写。
 * </p>
 * <p>
 * 同时内聚前缀拼装（{@link #compose(String)}）与校验（{@link #validate(String)})操作， 操作基于自身
 * prefix/typeName，调用方无需再传这些参数（如 {@code DEF.compose(body)} / {@code DEF.validate(value)}）。
 * </p>
 * <p>
 * {@link #validate(String)} 返回 void，由子类紧凑构造器调用——构造器是所有构造路径（new / of / Jackson 反序列化）的唯一入口，
 * 校验收敛于此即保证"构造即合法"，外部无法绕过。
 * </p>
 *
 * @param prefix 前缀（如 "ses_"）
 * @param typeName 类型中文名（用于错误信息，如"会话"）
 */
record IdDefinition(String prefix, String typeName) {

	/** 前缀拼装：prefix + body */
	String compose(String body) {
		return prefix + body;
	}

	/**
	 * 校验字符串：非空 + 前缀匹配。非法直接抛 {@link IllegalArgumentException}。
	 * <p>
	 * 由子类紧凑构造器调用，作为所有构造路径的统一校验关口。
	 * </p>
	 * @param value 待校验字符串
	 */
	void validate(String value) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(typeName + " ID 不能为空");
		}
		if (!value.startsWith(prefix)) {
			throw new IllegalArgumentException(typeName + " ID 必须以 '" + prefix + "' 前缀: " + value);
		}
	}

}
