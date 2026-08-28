package com.yuemo.ai.chat.domain.model.configuration;

import java.util.List;

/**
 * 业务配置生效快照（yml 默认值 + settings.json 覆盖项合并后的最终生效配置）。
 * <p>
 * 由 {@code BusinessConfigHolder.current()}
 * 返回，所有业务消费者（Shell/Read/Ask/Compactor/LlmHttp/MCP/Web/ Subagent）通过注入 Holder
 * 拿到此快照，读取各自关心的字段。 副作用消费者通过监听段级变更事件（如 {@code CompatibilityChangedEvent}）在 快照变更时执行副作用（如重建
 * OkHttp/MCP client）。
 * </p>
 * <p>
 * 不变性：本 record 为不可变快照，Holder 通过 volatile 字段整体替换发布新版本， 消费者拿到的快照引用不会被修改， 读取时永远拿到某个一致版本的快照。
 * </p>
 *
 * @param chat 聊天业务配置（ask/compaction/llmHttp/retry/turn/todo/debug）——必有值（yml 提供默认）
 * @param tools 工具业务配置（bash/read/subagent/web/common/fileEdit/fileWrite/workflow）——必有值
 * @param mcp MCP 全局参数配置——必有值
 * @param agents Agent 全局配置段——必有值
 * @param memory 记忆模块配置段（embedding/storePath/maxExtractLength/lifecycle）——必有值（yml 提供默认）
 * @param theme 主题模式（system/light/dark），null 表示未在 settings.json 中覆盖（由前端使用 system 兜底）
 * @param trustedWorkspaces 已信任的目录集合（绝对路径），空表示无信任目录
 */
public record BusinessConfigSnapshot(ChatSettings.ChatSection chat, ChatSettings.ToolsSection tools,
		ChatSettings.McpSection mcp, ChatSettings.AgentsSection agents, ChatSettings.MemorySection memory, String theme,
		List<String> trustedWorkspaces) {

	/** 快照的简化描述（仅用于日志，避免暴露完整配置） */
	@Override
	public String toString() {
		return "BusinessConfigSnapshot{theme=" + theme + ", trustedWorkspaces.size=" + trustedWorkspaces.size()
				+ ", mcp.enabled=" + (mcp != null && mcp.enabled()) + ", memory.enabled="
				+ (memory != null && Boolean.TRUE.equals(memory.enabled())) + "}";
	}

}
