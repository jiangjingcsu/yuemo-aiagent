package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.RuleDefinition;

/**
 * 规则文件列表响应 DTO。
 * <p>
 * 设置页"Rules"tab 通过 {@code GET /api/rules} 加载规则文件列表（全局级 + 项目级叠加）。 每个规则文件对应一个
 * {@link RuleInfo}，前端按 scope 分类显示（全局级 / 项目级），按 name 展示、按 content 渲染 Markdown 预览。
 * </p>
 *
 * @param rules 规则信息列表（全局在前，项目在后）
 */
public record RuleResponse(List<RuleInfo> rules) {

	/**
	 * 从 domain {@link RuleDefinition} 列表转换。
	 * @param rules domain 规则定义列表
	 * @return 响应 DTO
	 */
	public static RuleResponse from(List<RuleDefinition> rules) {
		List<RuleInfo> ruleInfos = rules.stream()
			.map(r -> new RuleInfo(r.scope().code(), r.name(), r.content()))
			.toList();
		return new RuleResponse(ruleInfos);
	}

	/**
	 * 单个规则文件信息。
	 *
	 * @param scope 来源层级（{@code global} 全局级 / {@code project} 项目级）
	 * @param name 规则名称（文件名不含扩展名）
	 * @param content 规则文件完整内容（Markdown 文本）
	 */
	public record RuleInfo(String scope, String name, String content) {
	}

}
