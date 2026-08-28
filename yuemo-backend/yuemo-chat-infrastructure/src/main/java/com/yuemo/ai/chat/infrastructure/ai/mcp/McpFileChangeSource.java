package com.yuemo.ai.chat.infrastructure.ai.mcp;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprint;
import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprintScanner;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.ReloadableContentSource;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * MCP 内容源 —— 承载 {@code mcp.json} 单文件动态感知兜底。
 * <p>
 * 与 skill/agent/rules/yuemo.md 这类「本地目录 + workspace 维度」内容不同，MCP 是远程连接、全局配置（
 * {@code ~/.yuemoagent/mcp.json}）、无 workspace 维度，因此：
 * </p>
 * <ul>
 * <li>{@code resourceType()} 返回 {@code "mcp"}（与其它源区分）</li>
 * <li>{@code fingerprint()} 仅感知全局 {@code mcp.json} 单文件（经
 * {@link WorkspaceLayout#mcpConfigFile()}）</li>
 * <li>{@code reload()} 调 {@link YuemoMcpClientManager#reload()}：关闭所有现有 client 并从 mcp.json
 * 重新加载配置</li>
 * </ul>
 * <p>
 * <b>主链路仍为 {@code McpConfigChangedEvent}</b>：配置经 API 增删改会自动发事件触发 reload，本实现仅作为 「用户直接编辑
 * mcp.json 未走配置接口」时的指纹兜底（设计文档 §11.2），二者互补不冲突。
 * </p>
 * <p>
 * 重连较重（关闭全部 client），仅当指纹真正变化时触发，非每 step 无谓重连。
 * </p>
 */
@Component
@Slf4j
public class McpFileChangeSource implements ReloadableContentSource {

	private final YuemoMcpClientManager mcpClientManager;

	public McpFileChangeSource(YuemoMcpClientManager mcpClientManager) {
		this.mcpClientManager = mcpClientManager;
	}

	@Override
	public String resourceType() {
		return "mcp";
	}

	@Override
	public ContentFingerprint fingerprint(Workspace workspace) {
		// mcp.json 是全局单文件，无 workspace 维度；用单文件指纹感知（mtime + 大小）
		return ContentFingerprintScanner.fingerprintFile(WorkspaceLayout.mcpConfigFile());
	}

	@Override
	public void reload() {
		log.info("[MCP-SOURCE] mcp.json 变化，触发 MCP 客户端重载");
		mcpClientManager.reload();
	}

}