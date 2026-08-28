package com.yuemo.ai.chat.infrastructure.channel.lark;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.channel.lark.ChatWorkspaceBindings;
import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.infrastructure.io.JsonFileStore;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 飞书绑定存储 JSON 实现：持久化到 {@code ~/.yuemoagent/lark-bindings.json}。
 * <p>
 * 复用 {@link JsonFileStore} 模板（{@link ReentrantLock} + 原子写）实现 load/save，路径由
 * {@link WorkspaceLayout#larkBindingsFile()} 统一解析，不外部拼接。
 * </p>
 * <p>
 * ponytail：当前单文件读-改-写足够（单用户、低频），未引入数据库/端口之上的并发事务。升级路径：如需多进程一致性， 换实现到数据库并由
 * {@code LarkBindingStore} 端口隔离，应用层零改动。
 * </p>
 */
@Slf4j
public class LarkBindingStoreJson extends JsonFileStore<LarkBindings> implements LarkBindingStore {

	public LarkBindingStoreJson(ObjectMapper objectMapper) {
		super(objectMapper, WorkspaceLayout.larkBindingsFile(), LarkBindings.class, "飞书绑定文件");
	}

	@Override
	protected LarkBindings emptyValue() {
		return LarkBindings.empty();
	}

	@Override
	public Optional<ChatWorkspaceBindings> workspaceBindingsForChat(String chatId) {
		return Optional.ofNullable(load().chatBindings().get(chatId));
	}

	@Override
	public void bindWorkspace(String chatId, String workspaceId, String directory, String name) {
		LarkBindings current = load();
		ChatWorkspaceBindings existing = current.chatBindings().get(chatId);
		Map<String, ChatWorkspaceBindings.WorkspaceBinding> workspaces = new LinkedHashMap<>();
		if (existing != null) {
			workspaces.putAll(existing.workspaces());
		}
		workspaces.put(workspaceId, new ChatWorkspaceBindings.WorkspaceBinding(directory, name));
		current.chatBindings().put(chatId, new ChatWorkspaceBindings(workspaceId, workspaces));
		save(current);
		log.info("[LarkBindings] 绑定会话->工作区 | chatId={} | workspaceId={} | name={} | directory={}", chatId, workspaceId,
				name, directory);
	}

	@Override
	public void switchActiveWorkspace(String chatId, String workspaceId) {
		LarkBindings current = load();
		ChatWorkspaceBindings existing = current.chatBindings().get(chatId);
		if (existing == null || !existing.workspaces().containsKey(workspaceId)) {
			throw new IllegalArgumentException("工作区未绑定，无法切换: " + workspaceId);
		}
		current.chatBindings().put(chatId, new ChatWorkspaceBindings(workspaceId, existing.workspaces()));
		save(current);
		log.info("[LarkBindings] 会话切换激活工作区 | chatId={} | workspaceId={}", chatId, workspaceId);
	}

	@Override
	public Optional<String> directoryForChat(String chatId) {
		return workspaceBindingsForChat(chatId).map(b -> b.directoryOf(b.activeWorkspaceId())).flatMap(o -> o);
	}

	@Override
	public List<String> chatIdsForDirectory(String directory) {
		return load().chatBindings()
			.entrySet()
			.stream()
			// 仅推给「当前激活工作区」指向该目录的会话：用 /yuemo 切走工作区的会话不再收到被切走工作区的会话镜像，
			// 与入站路由 directoryForChat(activeWorkspaceId) 语义对齐（避免跨工作区串流）。
			.filter(e -> e.getValue()
				.directoryOf(e.getValue().activeWorkspaceId())
				.map(d -> directory.equals(d))
				.orElse(false))
			.map(Map.Entry::getKey)
			.toList();
	}

	@Override
	public Optional<String> sessionIdFor(String chatId, String workspaceId, String userId) {
		Map<String, String> byUser = load().sessionsByChat().getOrDefault(chatId, Map.of()).get(workspaceId);
		return Optional.ofNullable(byUser).map(m -> m.get(userId)).filter(id -> id != null && !id.isBlank());
	}

	@Override
	public void bindSession(String chatId, String workspaceId, String userId, String sessionId) {
		LarkBindings current = load();
		Map<String, Map<String, String>> byWorkspace = current.sessionsByChat()
			.computeIfAbsent(chatId, k -> new LinkedHashMap<>());
		Map<String, String> byUser = byWorkspace.computeIfAbsent(workspaceId, k -> new LinkedHashMap<>());
		byUser.put(userId, sessionId);
		save(current);
		log.info("[LarkBindings] 绑定会话内用户->会话 | chatId={} | workspaceId={} | userId={} | sessionId={}", chatId,
				workspaceId, userId, sessionId);
	}

}