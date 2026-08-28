package com.yuemo.ai.chat.domain.enums;

import java.util.stream.Stream;

/**
 * 提示词段落标识接口（SYSTEM / USER 双枚举的公共类型）。
 *
 * <p>
 * 段落的通道归属由实现枚举<b>物理决定</b>：{@link SystemSectionKey} 归 USER 之外的 SYSTEM 通道，
 * {@link UserSectionKey} 归 USER 通道。因此本接口提供 {@link #channel()} 默认实现，按实现类型推导通道， 不再需要额外的字段或
 * Provider 声明。
 * </p>
 *
 * <p>
 * <b>排序</b>：每个枚举实现携带各自通道内独立的 {@code order}（按整百预留插入间隙），Assembler 按 {@link #order()} 升序遍历全部
 * Provider 产出的段落。各通道独立编排，跨通道不再共享一把顺序尺。
 * </p>
 *
 * <p>
 * {@link #name()} 由枚举实现持有（枚举继承自 {@link Enum#name()}），前端展示 key 名不依赖具体枚举属类，
 * 仅依赖常量名——拆分前后枚举名保持不变，前端协议不受影响。
 * </p>
 */
public interface SectionKey {

	/**
	 * 返回 code 值。
	 * @return code 字符串
	 */
	String code();

	/**
	 * 返回中文描述。
	 * @return 描述文本
	 */
	String desc();

	/**
	 * 返回段落排序权重（数值小排前；各通道内独立编排）。
	 * @return 排序权重
	 */
	int order();

	/**
	 * 返回段落归属通道（由实现枚举推导：SystemSectionKey→SYSTEM，UserSectionKey→USER）。
	 * @return 段落归属通道
	 */
	default PromptChannel channel() {
		return this instanceof SystemSectionKey ? PromptChannel.SYSTEM : PromptChannel.USER;
	}

	/**
	 * 枚举常量名（前端展示 key 用，由枚举继承自 {@link Enum#name()}）。
	 * @return 枚举常量名
	 */
	String name();

	/**
	 * 全量段落枚举（SYSTEM + USER 双枚举合并），供统一遍历/反查。
	 * @return 全部段落标识
	 */
	static Stream<SectionKey> all() {
		return Stream.concat(java.util.Arrays.stream(SystemSectionKey.values()),
				java.util.Arrays.stream(UserSectionKey.values()));
	}

	/**
	 * 根据 code 字符串反查段落标识（遍历 SYSTEM/USER 双枚举）。
	 * @param code code 字符串
	 * @return 对应段落标识
	 * @throws IllegalArgumentException 未知 code 时抛出
	 */
	static SectionKey fromCode(String code) {
		return all().filter(k -> k.code().equals(code))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException("未知的SectionKey编码: " + code));
	}

}