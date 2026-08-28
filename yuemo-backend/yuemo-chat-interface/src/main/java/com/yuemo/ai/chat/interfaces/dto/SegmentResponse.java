package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.FieldMeta;

/**
 * 段级配置 GET 响应包装（生效值 + 该段字段元数据）。
 * <p>
 * 各段 Controller 的 GET /api/config/{segment} 统一返回本类型，前端一次性拿到：
 * <ul>
 * <li>{@code values}：该段当前生效值（类型按段不同：appearance→String，workspaces→List&lt;String&gt;，
 * model→{@link com.yuemo.ai.chat.domain.model.configuration.ModelSegmentValue}，chat/tools/mcp/agents→对应
 * section record），用于表单回填</li>
 * <li>{@code metadata}：该段字段元数据（按 {@code ConfigSegment.metadataGroup} 过滤），前端据此渲染表单控件
 * （NInputNumber/NSelect/NSwitch）并做前端校验，后端 PATCH 时按此做硬限制校验。 workspaces/model 段无标量字段
 * 元数据，返回空列表</li>
 * </ul>
 * </p>
 *
 * @param values 该段生效值
 * @param metadata 该段字段元数据列表（无元数据段为空列表）
 * @param <T> 段值类型
 */
public record SegmentResponse<T>(T values, List<FieldMeta> metadata) {

	/** 从段值 + 元数据列表构造 */
	public static <T> SegmentResponse<T> of(T values, List<FieldMeta> metadata) {
		return new SegmentResponse<>(values, metadata);
	}

}
