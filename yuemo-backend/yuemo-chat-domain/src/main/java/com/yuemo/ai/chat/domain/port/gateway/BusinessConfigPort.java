package com.yuemo.ai.chat.domain.port.gateway;

import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;

/**
 * 业务配置运行时端口（application 层访问生效配置的入口）。
 * <p>
 * 由 infrastructure 层的 {@code BusinessConfigHolder} 实现，提供当前生效业务配置快照（yml 默认 + settings.json
 * 覆盖项合并结果）与 PATCH 立即生效能力。 application 层的 {@code AdminApplicationService} 通过本端口为
 * {@code SettingsController} 提供生效快照，避免 application 层直接依赖 infrastructure 的 Holder（违反 DDD
 * 分层）。
 * </p>
 * <p>
 * <b>与 {@link ChatSettingsProvider} 的区别</b>：{@code ChatSettingsProvider} 返回的是
 * settings.json 中的<b>原始覆盖项</b>（不含 yml 默认）；本端口返回的是<b>合并后的生效快照</b>。model
 * 配置段（defaultModel/providers） 无 yml 默认，仍通过 {@code ChatSettingsProvider.load()}
 * 获取；业务段（chat/tools/mcp）通过本端口获取生效值。
 * </p>
 *
 * @see com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot
 */
public interface BusinessConfigPort {

	/**
	 * 返回当前生效的业务配置快照（yml 默认 + settings.json 覆盖项合并结果）。
	 * <p>
	 * 快照为不可变引用，Holder 通过 volatile 整体替换发布新版本。多次调用之间可能拿到不同版本（PATCH 后）， 但每次调用拿到的总是一致版本。
	 * </p>
	 * @return 当前生效快照（非 null；启动后必有值）
	 */
	BusinessConfigSnapshot current();

	/**
	 * PATCH 业务配置段并立即生效。
	 * <p>
	 * 流程：写盘 + 校验 → 重新合并 yml 默认 + 新覆盖项 → 发布段级副作用事件通知消费者 → 返回新快照。同步串行化保证写-合并-发布原子性。
	 * </p>
	 * @param patches 字段路径→值（如 {@code "chat.ask.timeoutSeconds"→120}，{@code null}
	 * 表示删除该字段回退 yml 默认）
	 * @return 合并后的新业务配置快照（与 {@link #current()} 一致）
	 */
	BusinessConfigSnapshot patchAndSave(Map<String, Object> patches);

	/**
	 * PATCH 指定功能段并立即生效（按段发对应副作用事件）。
	 * <p>
	 * 有副作用的段发布对应领域事件（model→{@code ModelConfigChangedEvent}，
	 * tts→{@code TtsConfigChangedEvent}，asr→{@code AsrConfigChangedEvent}，
	 * chat→{@code ChatConfigChangedEvent}，
	 * mcp→{@code McpConfigChangedEvent}）；无副作用的段（appearance/workspaces/tools/agents）仅写盘+合并生效，不发事件。
	 * </p>
	 * <p>
	 * model/tts/asr 段特殊：providers/defaultModel/defaultAgent 等无 yml 默认值，不走合并流程， 写盘后直接发事件由
	 * listener 调 {@code modelRegistry.reload()}/{@code TtsProviderRegistry.reload()}/
	 * {@code AsrProviderRegistry.reload()} 重建对应 provider。
	 * </p>
	 * @param segment 配置功能段
	 * @param patches 字段路径→值（相对段根），null 值表示删除字段
	 * @return 合并后的新业务配置快照（model 段返回未变更的旧快照）
	 */
	BusinessConfigSnapshot patchSegment(ConfigSegment segment, Map<String, Object> patches);

}
