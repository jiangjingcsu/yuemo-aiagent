package com.yuemo.ai.chat.domain.port.registry;

/**
 * ASR Provider 注册中心端口 —— 暴露「重建全部 ASR provider 实例」能力。
 * <p>
 * 与 {@code AsrSettingsProvider}（仅重读配置快照）不同，本端口对应 {@code AsrProviderRegistry#reload()}：
 * 根据最新 ASR 配置重建所有 {@code AsrProvider} 实例。供 application 层 {@code AdminApplicationService}
 * 触达 infra 层 registry，避免上层直接依赖 concrete Registry。
 * </p>
 * <p>
 * 用途：设置页「ASR 重载」按钮——用户手动编辑 settings.json 后，无需重启，主动重建 provider 实例让新配置生效。
 * </p>
 */
public interface AsrProviderRegistryPort extends Reloadable {

}