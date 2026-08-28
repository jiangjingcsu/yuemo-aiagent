package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.port.registry.McpServerConfigPort;
import com.yuemo.ai.chat.infrastructure.io.JsonFileStore;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

/**
 * MCP 配置加载器：加载/保存 {@code ~/.yuemoagent/mcp.json}。
 *
 * <p>
 * 管理用户级 MCP server 配置（local/remote）与安全开关（security.checkCommand）。 所有 workspace 共享此配置， 与
 * settings.json/context.json/workspaces.json 平级。
 * </p>
 *
 * <p>
 * load/save 的 IO 与异常处理由父类 {@link JsonFileStore} 统一封装，本类只关注业务方法（saveServer/removeServer
 * 等）。
 * </p>
 *
 * <p>
 * 加载策略（对齐 {@link com.yuemo.ai.chat.infrastructure.ai.chat.ChatSettingsLoader}）： 文件不存在/为空
 * → WARN + empty；JSON 格式错误 → 抛 {@link IllegalStateException}。
 * </p>
 *
 * <p>
 * 保存策略：synchronized 原子覆盖写（缩进 2 空格），父目录不存在时自动创建。 单个 server 的增删改通过
 * {@link #saveServer}/{@link #removeServer} 完成，内部 load → 修改 → save 全量覆盖。
 * </p>
 */
@Slf4j
@Component
public class McpConfigLoader extends JsonFileStore<McpConfigLoader.McpConfigFile> implements McpServerConfigPort {

	public McpConfigLoader(ObjectMapper objectMapper) {
		super(objectMapper, WorkspaceLayout.mcpConfigFile(), McpConfigFile.class, "mcp.json");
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
	 * mcp.json 根结构（servers 映射 + 安全开关）。
	 *
	 * @param servers server 名称 → 配置（local/remote 多态，Jackson 按 type 字段判别）
	 * @param security 命令安全开关（null 时 compact constructor 规整为默认值）
	 */
	public record McpConfigFile(Map<String, McpServerConfig> servers, Security security) {

		public McpConfigFile {
			servers = servers == null ? Map.of() : Map.copyOf(servers);
			security = security == null ? new Security(false) : security;
		}

		/**
		 * 安全开关配置。
		 *
		 * @param checkCommand 是否对 stdio server 的 command 做危险命令黑名单校验（默认 false，信任用户配置）
		 */
		public record Security(boolean checkCommand) {
		}

		/** 返回空配置（无 server，不校验命令） */
		public static McpConfigFile empty() {
			return new McpConfigFile(Map.of(), new Security(false));
		}

	}

	@Override
	protected McpConfigFile emptyValue() {
		return McpConfigFile.empty();
	}

	/**
	 * 加载完整 MCP 配置。
	 * <p>
	 * 委托父类 {@link JsonFileStore#load()} 完成文件 IO 与异常处理， 加载成功后打印 INFO 日志记录 server 数量与
	 * checkCommand 开关。
	 * </p>
	 */
	@Override
	public McpConfigFile load() {
		McpConfigFile config = super.load();
		if (!config.servers().isEmpty()) {
			log.info("已加载 MCP 配置: {} 个 server，checkCommand={}", config.servers().size(),
					config.security().checkCommand());
		}
		return config;
	}

	/**
	 * 加载所有 server 配置（name → config）。
	 * @return 不可变映射（文件不存在或为空时返回空 Map）
	 */
	public Map<String, McpServerConfig> loadServers() {
		return load().servers();
	}

	@Override
	public Optional<McpServerConfig> getServer(String name) {
		return Optional.ofNullable(loadServers().get(name));
	}

	@Override
	public List<McpServerConfig> listServers() {
		return List.copyOf(loadServers().values());
	}

	/**
	 * 是否启用命令安全校验（mcp.json 的 security.checkCommand）。
	 */
	public boolean isCheckCommandEnabled() {
		return load().security().checkCommand();
	}

	/**
	 * 新增或更新单个 server 配置（全量 load → put → save）。
	 * @param config server 配置（name 作为 key）
	 */
	public void saveServer(McpServerConfig config) {
		writeLock.lock();
		try {
			McpConfigFile current = load();
			Map<String, McpServerConfig> mutable = new LinkedHashMap<>(current.servers());
			mutable.put(config.name(), config);
			save(new McpConfigFile(mutable, current.security()));
		}
		finally {
			writeLock.unlock();
		}
	}

	/**
	 * 删除单个 server 配置（全量 load → remove → save）。
	 * @param name server 名称
	 * @return 是否实际删除（true=存在并已删除，false=不存在）
	 */
	public boolean removeServer(String name) {
		writeLock.lock();
		try {
			McpConfigFile current = load();
			Map<String, McpServerConfig> mutable = new LinkedHashMap<>(current.servers());
			McpServerConfig removed = mutable.remove(name);
			if (removed == null) {
				return false;
			}
			save(new McpConfigFile(mutable, current.security()));
			return true;
		}
		finally {
			writeLock.unlock();
		}
	}

}
