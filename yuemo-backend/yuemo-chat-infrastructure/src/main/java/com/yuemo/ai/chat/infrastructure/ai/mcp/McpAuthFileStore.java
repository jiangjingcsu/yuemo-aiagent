package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpAuthToken;
import com.yuemo.ai.chat.domain.port.registry.McpAuthPort;
import com.yuemo.ai.chat.infrastructure.io.JsonFileStore;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

/**
 * MCP OAuth 凭证文件存储：实现 {@link McpAuthPort}，持久化到 {@code ~/.yuemoagent/mcp-auth.json}。
 *
 * <p>
 * 管理所有 MCP server 的 OAuth token（access_token/refresh_token/expires_at）， 所有 workspace
 * 共享此文件， 与 mcp.json 平级。对齐 {@link McpConfigLoader} 的加载/保存策略。
 * </p>
 *
 * <p>
 * load/save 的 IO 与异常处理由父类 {@link JsonFileStore} 统一封装，本类只关注业务方法（saveToken/removeToken 等）。
 * </p>
 *
 * <p>
 * 保存策略：synchronized 原子覆盖写（缩进 2 空格），父目录不存在时自动创建。 单个 server 的增删改通过
 * {@link #saveToken}/{@link #removeToken} 完成，内部 load → 修改 → save 全量覆盖。
 * </p>
 */
@Slf4j
@Component
public class McpAuthFileStore extends JsonFileStore<McpAuthFileStore.McpAuthFile> implements McpAuthPort {

	public McpAuthFileStore(ObjectMapper objectMapper) {
		super(objectMapper, WorkspaceLayout.mcpAuthFile(), McpAuthFile.class, "mcp-auth.json");
	}

	/**
	 * 写锁：保证 load→改→save 全量覆盖的串行化。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本服务运行在虚拟线程池上，{@code synchronized}
	 * 在持锁阻塞时会 pin 虚拟线程到载体线程，{@link ReentrantLock} 不触发 pinning。
	 * </p>
	 */
	private final ReentrantLock writeLock = new ReentrantLock();

	/**
	 * mcp-auth.json 根结构（serverName → token 映射）。
	 *
	 * @param tokens server 名称 → OAuth token
	 */
	public record McpAuthFile(Map<String, McpAuthToken> tokens) {

		public McpAuthFile {
			tokens = tokens == null ? Map.of() : Map.copyOf(tokens);
		}

		public static McpAuthFile empty() {
			return new McpAuthFile(Map.of());
		}

	}

	@Override
	protected McpAuthFile emptyValue() {
		return McpAuthFile.empty();
	}

	@Override
	public Optional<McpAuthToken> loadToken(String serverName) {
		Map<String, McpAuthToken> tokens = load().tokens();
		return Optional.ofNullable(tokens.get(serverName));
	}

	@Override
	public void saveToken(String serverName, McpAuthToken token) {
		writeLock.lock();
		try {
			McpAuthFile current = load();
			Map<String, McpAuthToken> mutable = new LinkedHashMap<>(current.tokens());
			mutable.put(serverName, token);
			save(new McpAuthFile(mutable));
			log.info("[MCP-AUTH] 已保存 OAuth token: server={}", serverName);
		}
		finally {
			writeLock.unlock();
		}
	}

	@Override
	public boolean removeToken(String serverName) {
		writeLock.lock();
		try {
			McpAuthFile current = load();
			Map<String, McpAuthToken> mutable = new LinkedHashMap<>(current.tokens());
			McpAuthToken removed = mutable.remove(serverName);
			if (removed == null) {
				return false;
			}
			save(new McpAuthFile(mutable));
			log.info("[MCP-AUTH] 已删除 OAuth token: server={}", serverName);
			return true;
		}
		finally {
			writeLock.unlock();
		}
	}

}
