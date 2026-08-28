package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

/**
 * model 段配置值（GET/PATCH /api/config/model 返回值）。
 *
 * <p>
 * model 段是 ChatSettings 中无 yml 默认值的顶层段，由 {@code defaultModel}、{@code defaultAgent}、
 * {@code providers} 三字段组成。其他业务段（chat/tools/mcp/agents）各自有独立的 section record， 唯独 model
 * 段没有独立 record，故定义本类型作为段级 GET/PATCH 的统一返回值。
 * </p>
 *
 * <p>
 * <b>放置在 domain 层原因</b>：本类型是 ChatSettings 三个字段的领域投影，由
 * {@code AdminApplicationService.getSegment(MODEL)} 构造返回。 application 层无法依赖 interface 层，
 * 故不能放在 interface/dto 下。与 {@link FieldMeta}、{@link ChatSettings} 同包，符合 DDD 分层。
 * </p>
 *
 * @param defaultModel 默认模型选择器（用户在 InputBar 切换模型时持久化），可为 null
 * @param defaultAgent 默认主 Agent 名（用户未指定 agent 时使用），可为 null
 * @param providers 提供商映射（key 为提商标识），非 null（空时为空 Map）
 */
public record ModelSegmentValue(ModelSelector defaultModel, String defaultAgent,
		Map<String, ChatSettings.ProviderDefinition> providers) {

	public ModelSegmentValue {
		providers = providers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(providers));
	}

	/**
	 * 从 ChatSettings 投影出 model 段值。
	 * @param settings 完整 ChatSettings（取其 chatModels 下 defaultModel/defaultAgent/providers
	 * 三字段）
	 * @return model 段值
	 */
	public static ModelSegmentValue from(ChatSettings settings) {
		ChatSettings.ChatModels cm = settings.chatModels();
		return new ModelSegmentValue(cm != null ? cm.defaultModel() : null, cm != null ? cm.defaultAgent() : null,
				cm != null ? cm.providers() : Map.of());
	}

}
