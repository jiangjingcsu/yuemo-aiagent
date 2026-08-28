package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolDescription;

/**
 * 工具详情列表响应 DTO（用于设置页展示）。
 *
 * @param tools 工具详情列表
 */
public record ToolDetailResponse(List<ToolDetail> tools) {

	/**
	 * 从 ToolDescription 列表转换。
	 * @param toolDescriptions 工具描述列表
	 */
	public static ToolDetailResponse from(List<ToolDescription> toolDescriptions) {
		List<ToolDetail> toolDetails = toolDescriptions.stream()
			.map(t -> new ToolDetail(t.name(), t.description(), t.scope().code()))
			.toList();
		return new ToolDetailResponse(toolDetails);
	}

	/**
	 * 单个工具详情。
	 *
	 * @param name 工具名
	 * @param description 工具描述
	 * @param scope 资源来源层级 code（embedded/global/project），前端按此字段分组显示
	 */
	public record ToolDetail(String name, String description, String scope) {
	}

}
