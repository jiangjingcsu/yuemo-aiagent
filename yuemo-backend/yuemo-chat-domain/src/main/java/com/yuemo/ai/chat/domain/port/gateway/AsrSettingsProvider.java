package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.configuration.AsrSettings;
import com.yuemo.ai.chat.domain.port.registry.Reloadable;

/**
 * ASR 配置提供者端口（独立于 {@link ChatSettingsProvider} 与 {@link TtsSettingsProvider}）。
 * <p>
 * 将 {@link AsrSettings} 的读取能力抽象为 domain 端口，供 application 层的
 * {@code AdminApplicationService} 与 infrastructure 层的 {@code AsrProviderRegistry} 调用，
 * 避免上层直接依赖 infrastructure 的 {@code AsrSettingsLoader}。
 * </p>
 * <p>
 * <b>与 {@link ChatSettingsProvider} 的区别</b>：{@code ChatSettingsProvider} 返回的是
 * LLM/业务配置（ChatSettings，不含 ASR 字段）；本端口返回的是 ASR 配置（AsrSettings）。 两者读取同一个 settings.json
 * 文件的不同字段段，但配置体系完全独立：各自的 record、 各自的加载器、各自的事件路径。
 * </p>
 * <p>
 * <b>覆盖项语义</b>：本端口返回的 {@link AsrSettings} 是 settings.json 中 {@code asr} 字段下的 原始覆盖项。ASR 段无
 * yml 默认值，不走合并流程。
 * </p>
 * <p>
 * 继承 {@link Reloadable} 与其它 Registry/Provider 语义一致：调用 {@link #reload()} 重新读盘后下次
 * {@link #load()} 拿到最新配置。
 * </p>
 */
public interface AsrSettingsProvider extends Reloadable {

	/**
	 * 加载当前 ASR 配置（最新一次磁盘读取的覆盖项快照）。
	 * <p>
	 * 返回的 {@link AsrSettings} 为不可变 record，调用方可安全缓存。文件不存在或为空、 或 settings.json 中无 asr 字段时返回
	 * {@link AsrSettings#empty()}，不抛异常。
	 * </p>
	 * @return 当前 ASR 配置快照（非 null）
	 */
	AsrSettings load();

}