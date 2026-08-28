package com.yuemo.ai.chat.infrastructure.ai.chat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

import lombok.extern.slf4j.Slf4j;

/**
 * ChatClient 注册中心（预构建 + 缓存 + reload）。
 * <p>
 * 启动时按 ModelSelector 预构建"裸 ChatClient"（仅绑定 ChatModel，不预绑任何 advisor），缓存到
 * {@code Map<ModelSelector, ChatClient>}。使用时按 selector 直接取，per-request 的
 * tools/toolContext/advisor 通过 {@code chatClient.prompt().tools(...).toolContext(...).advisors(...)}
 * 注入（Spring AI 2.0 支持 prompt 级注入，完全覆盖 builder 级默认值）；纯文本场景（摘要、标题生成）
 * 直接用裸 client 即可，不背任何 advisor。
 * </p>
 * <p>
 * 线程安全：{@link ChatClient} 为不可变配置，{@code prompt()} 每次返回新的 {@code ChatClientRequestSpec}，
 * 可被多请求并发复用。
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["构造时"] --> B["遍历 chatModelRegistry.listSelectors()"]
 *     B --> C["ChatClient.builder(chatModel)"]
 *     C --> D["存入 Map<ModelSelector, ChatClient>"]
 *     D --> E["volatile 替换"]
 *     F["getChatClient(selector)"] --> G["resolveSelector(selector)"]
 *     G --> H["clients.get(selector)"]
 *     H --> I["返回预构建 ChatClient"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class ChatClientRegistry {

	private final ChatModelRegistry chatModelRegistry;

	/** 预构建的 ChatClient 缓存：ModelSelector -> ChatClient（volatile 保证可见性，指向不可变 Map） */
	private volatile Map<ModelSelector, ChatClient> clients;

	public ChatClientRegistry(ChatModelRegistry chatModelRegistry) {
		this.chatModelRegistry = chatModelRegistry;
		this.clients = buildClients();
		log.info("[CHAT-CLIENT] 预构建完成，共 {} 个 ChatClient", this.clients.size());
	}

	/** 获取当前配置快照（委托给 ChatModelRegistry，reload 后同步更新） */
	public ChatSettings currentSettings() {
		return chatModelRegistry.currentSettings();
	}

	/**
	 * 按 selector 获取预构建的 ChatClient。
	 * <p>
	 * 返回的 ChatClient 已绑定 ChatModel，但未绑定 tools/toolContext。 调用方需通过
	 * {@code prompt().tools(...).toolContext(...)} 注入 per-request 状态。
	 * </p>
	 * @param selector 模型选择，可为 null 使用默认模型
	 * @return 预构建的 ChatClient
	 */
	public ChatClient getChatClient(ModelSelector selector) {
		ModelSelector resolved = chatModelRegistry.resolveSelector(selector);
		ChatClient client = clients.get(resolved);
		if (client == null) {
			throw new IllegalStateException("ChatClient 未预构建: " + resolved + "，请检查 settings.json 后调用 reload");
		}
		return client;
	}

	/**
	 * 按模型名跨所有 provider 查找首个匹配的 ModelSelector。
	 * <p>
	 * 委托 {@link ChatModelRegistry#findByModelName(String)}，供 Agent 模型名解析使用。 找不到返回
	 * empty，由调用方回退到主聊天模型。
	 * </p>
	 * @param modelName 模型名（纯名，不含 provider）
	 * @return 匹配的 ModelSelector；未找到返回 empty
	 */
	public Optional<ModelSelector> findByModelName(String modelName) {
		return chatModelRegistry.findByModelName(modelName);
	}

	/**
	 * 重新构建所有 ChatClient（先 reload ChatModelRegistry，再重建 ChatClient）。
	 * <p>
	 * 原子替换 volatile 引用，不影响进行中的流。
	 * </p>
	 */
	public void reload() {
		chatModelRegistry.reload();
		Map<ModelSelector, ChatClient> newClients = buildClients();
		this.clients = newClients;
		log.info("[CHAT-CLIENT] reload 完成，共 {} 个 ChatClient", newClients.size());
	}

	// ============ 私有方法 ============

	private Map<ModelSelector, ChatClient> buildClients() {
		Map<ModelSelector, ChatClient> result = new LinkedHashMap<>();
		for (ModelSelector selector : chatModelRegistry.listSelectors()) {
			ChatModel chatModel = chatModelRegistry.getModel(selector);
			// 裸 ChatClient：仅绑定 ChatModel，不预绑 advisor。需要工具调用/上下文压缩的调用方在 prompt 级
			// 按需注入 advisor（Spring AI 2.0 支持 prompt 级注入，且检测到已有 ToolAdvisor 会跳过默认自动注册）；
			// 纯文本场景（摘要生成、标题生成）直接用裸 client，不背 advisor，避免压缩器递归调用自身等隐患
			result.put(selector, ChatClient.builder(chatModel).build());
		}
		return Map.copyOf(result);
	}

}
