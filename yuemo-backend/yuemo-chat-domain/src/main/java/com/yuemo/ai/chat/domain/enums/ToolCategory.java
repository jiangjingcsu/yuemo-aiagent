package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;

/**
 * 工具分类枚举。
 * <p>
 * 标识工具的类别，用于权限判定、危险级别推断、工具可见性管理。 编译期可完整枚举的稳定分类，适用枚举。
 * </p>
 * <ul>
 * <li>READ_ONLY：只读工具（如读文件、搜索），无副作用</li>
 * <li>MUTATE_FILE：修改文件工具（如写文件、编辑），产生文件变更</li>
 * <li>EXECUTE：执行命令工具（如 Bash），有系统级副作用</li>
 * <li>NETWORK：网络访问工具（如 WebSearch/WebFetch），有外部网络副作用</li>
 * </ul>
 */
public enum ToolCategory {

	READ_ONLY("read_only", "只读"), MUTATE_FILE("mutate_file", "修改文件"), MUTATE_STATE("mutate_state", "修改状态"),
	EXECUTE("execute", "执行命令"), NETWORK("network", "网络访问");

	private final String code;

	private final String desc;

	ToolCategory(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	/** Jackson 序列化时输出 code 值 */
	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	/** 根据 code 反序列化查找，找不到则抛出 IllegalArgumentException */
	public static ToolCategory fromCode(String code) {
		return Arrays.stream(values())
			.filter(category -> category.code.equals(code))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException("未知的工具分类 code: " + code));
	}

	/** 是否为只读工具（无副作用） */
	public boolean isReadOnly() {
		return this == READ_ONLY;
	}

}
