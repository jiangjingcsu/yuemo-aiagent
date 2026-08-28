package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.YuemoMdDefinition;

/**
 * Yuemo.md 内容列表响应 DTO。
 * <p>
 * 设置页"Yuemo.md"tab 通过 {@code GET /api/yuemo-md} 加载文件内容（全局级 + 项目级各自独立保留）。
 * 文件不存在时返回空列表；仅全局存在时返回单元素列表（scope=global）；两层都存在时返回双元素列表 （全局在前，项目在后）。
 * </p>
 *
 * @param yuemoMd Yuemo.md 信息列表（全局在前，项目在后）
 */
public record YuemoMdResponse(List<YuemoMdInfo> yuemoMd) {

	/**
	 * 从 domain {@link YuemoMdDefinition} 列表转换。
	 * @param list domain Yuemo.md 定义列表
	 * @return 响应 DTO
	 */
	public static YuemoMdResponse from(List<YuemoMdDefinition> list) {
		List<YuemoMdInfo> infos = list.stream().map(d -> new YuemoMdInfo(d.scope().code(), d.content())).toList();
		return new YuemoMdResponse(infos);
	}

	/**
	 * 单个 Yuemo.md 文件信息。
	 *
	 * @param scope 来源层级（{@code global} 全局级 / {@code project} 项目级）
	 * @param content 文件完整内容（Markdown 文本）
	 */
	public record YuemoMdInfo(String scope, String content) {
	}

}
