package com.yuemo.ai.chat.domain.model.chatcontext;

import com.yuemo.ai.chat.domain.enums.PromptChannel;
import com.yuemo.ai.chat.domain.enums.SectionKey;

/**
 * 提示词段落值对象。
 * <p>
 * <b>来源与多文件拼接</b>：为支持 file://rules/yuemo.md 等多文件段落，文件路径不再作为独立字段携带， 而是由 Provider 在拼装时直接内联进
 * {@code text}（每文件以 {@code - {路径}\n{内容}} 块标注来源）， 消费端无需再依赖额外的 source 字段即可区分来源。
 * </p>
 * <p>
 * <b>通道归属</b>：段落通道不再作为独立字段，改为由 {@link #key()}（{@link SectionKey#channel()}）推导。
 * SYSTEM/USER 的归属已物理固化在 {@link com.yuemo.ai.chat.domain.enums.SystemSectionKey} /
 * {@link com.yuemo.ai.chat.domain.enums.UserSectionKey} 枚举类型上，消除"字段与枚举归属不一致"的隐患。
 * </p>
 *
 * @param key 段落标识（SYSTEM/USER 双枚举实现，通道由 key 归属推导）
 * @param text 段落文本内容
 */
public record PromptSection(SectionKey key, String text) {

	public PromptSection {
		if (key == null) {
			throw new IllegalArgumentException("段落标识不能为空");
		}
		if (text == null) {
			throw new IllegalArgumentException("段落文本不能为空");
		}
	}

	/**
	 * 段落归属通道（由 key 推导，不再独立存储）。
	 * @return 段落归属通道
	 */
	public PromptChannel channel() {
		return key.channel();
	}

}