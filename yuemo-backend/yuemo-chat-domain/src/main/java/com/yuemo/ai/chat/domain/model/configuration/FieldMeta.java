package com.yuemo.ai.chat.domain.model.configuration;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.ConfigFieldType;

/**
 * 配置字段元数据（描述单个业务配置字段的渲染与校验规则）。
 * <p>
 * 由后端统一提供给前端，前端据此渲染表单控件并做前端校验；后端 PATCH 时按本元数据做硬限制校验。 避免 min/max/枚举值在前后端各硬编码一份导致不一致。
 * </p>
 *
 * @param path 字段路径（点分，如 {@code chat.ask.timeoutSeconds}），与 ChatSettings 嵌套结构对应
 * @param group 所属分组（{@code appearance}/{@code chat}/{@code tools}/{@code mcp}），前端按 group
 * 路由到对应设置 tab
 * @param label 中文标签（表单字段名）
 * @param type 字段类型
 * @param min 数值型下限（含），null 表示不限制
 * @param max 数值型上限（含），null 表示不限制
 * @param step 数值型步进，null 表示默认步进
 * @param enumValues 枚举型可选值列表，非枚举型为 null
 * @param defaultValue 默认值（与 type
 * 对应：NUMBER→Number，BOOLEAN→Boolean，STRING/ENUM/PATH→String），null 表示无默认
 * @param unit 单位（如 {@code ms}/{@code s}/{@code 分钟}/{@code 行}），null 表示无单位
 * @param desc 描述说明，null 表示无
 * @param subGroup 子分组标识（如 {@code bash}/{@code read}/{@code compaction}），用于同 group
 * 内按功能子模块二次分组展示，null 表示无子分组
 * @param subGroupLabel 子分组中文标签（如 {@code Bash/PowerShell}/{@code 文件读取}/{@code 上下文压缩}），null
 * 表示无子分组
 */
public record FieldMeta(String path, String group, String label, ConfigFieldType type, Double min, Double max,
		Double step, List<String> enumValues, Object defaultValue, String unit, String desc, String subGroup,
		String subGroupLabel) {

	/** 构造数值型字段元数据（简化工厂，无子分组） */
	public static FieldMeta number(String path, String group, String label, double min, double max, double step,
			Object defaultValue, String unit, String desc) {
		return new FieldMeta(path, group, label, ConfigFieldType.NUMBER, min, max, step, null, defaultValue, unit, desc,
				null, null);
	}

	/** 构造布尔型字段元数据（简化工厂，无子分组） */
	public static FieldMeta bool(String path, String group, String label, boolean defaultValue, String desc) {
		return new FieldMeta(path, group, label, ConfigFieldType.BOOLEAN, null, null, null, null, defaultValue, null,
				desc, null, null);
	}

	/** 构造枚举型字段元数据（简化工厂，无子分组） */
	public static FieldMeta enumField(String path, String group, String label, List<String> enumValues,
			String defaultValue, String desc) {
		return new FieldMeta(path, group, label, ConfigFieldType.ENUM, null, null, null, enumValues, defaultValue, null,
				desc, null, null);
	}

	/** 构造字符串型字段元数据（简化工厂，无子分组） */
	public static FieldMeta string(String path, String group, String label, String defaultValue, String desc) {
		return new FieldMeta(path, group, label, ConfigFieldType.STRING, null, null, null, null, defaultValue, null,
				desc, null, null);
	}

	/** 构造路径型字段元数据（简化工厂，无子分组）：值为本机文件系统目录，前端渲染只读输入框 + 目录选择按钮 */
	public static FieldMeta pathField(String path, String group, String label, String defaultValue, String desc) {
		return new FieldMeta(path, group, label, ConfigFieldType.PATH, null, null, null, null, defaultValue, null, desc,
				null, null);
	}

	/**
	 * 构造列表型字段元数据（简化工厂，无子分组）。
	 * <p>
	 * 用于字符串数组字段（如 {@code microcompactToolWhitelist}），前端以逗号分隔单个输入框渲染， 后端按
	 * {@code List<String>} 校验与持久化。
	 * </p>
	 */
	public static FieldMeta list(String path, String group, String label, List<String> defaultValue, String desc) {
		return new FieldMeta(path, group, label, ConfigFieldType.LIST, null, null, null, null, defaultValue, null, desc,
				null, null);
	}

	/**
	 * 链式设置子分组（用于 all() 中对需要按功能子模块分组的字段调用）。
	 * @param subGroup 子分组标识（如 {@code bash}/{@code compaction}）
	 * @param subGroupLabel 子分组中文标签（如 {@code Bash/PowerShell}/{@code 上下文压缩}）
	 */
	public FieldMeta withSubGroup(String subGroup, String subGroupLabel) {
		return new FieldMeta(path, group, label, type, min, max, step, enumValues, defaultValue, unit, desc, subGroup,
				subGroupLabel);
	}

}
