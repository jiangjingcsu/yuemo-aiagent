package com.yuemo.ai.chat.infrastructure.config;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.configuration.ChatConfigChangedEvent;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatClientRegistry;
import com.yuemo.ai.chat.infrastructure.ai.chat.gateway.LlmRetryStreamAdvisor;

import lombok.extern.slf4j.Slf4j;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * chat 段配置变更副作用消费者（监听 {@link ChatConfigChangedEvent}）。
 *
 * <p>
 * 当 chat 段通过 PATCH 修改后，{@code BusinessConfigHolder.patchSegment(CHAT, ...)} 发布
 * {@link ChatConfigChangedEvent}（携带 previous/current 的 ChatSection）。本监听器对 llmHttp 子段做 diff：
 * </p>
 * <ul>
 * <li><b>chunkTimeoutMs 变化</b>：调 {@link LlmRetryStreamAdvisor#updateChunkTimeoutSecond(long)} 热更新
 * 运行中 advisor 的 chunk 超时阈值（无需重建 ChatModel）</li>
 * <li><b>其他超时项变化</b>（connect/read/write/call）：调 {@link ChatClientRegistry#reload()} 重建
 * ChatModel/ChatClient，让 OkHttp/RestClient/WebClient 的新超时生效</li>
 * </ul>
 *
 * <p>
 * <b>幂等性</b>：每个副作用操作都先做 diff 判断，无变化时不触发，多次相同 PATCH 不会重复执行副作用。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["ChatConfigChangedEvent"] --> B{"chunkTimeoutMs 变化?"}
 *     B -- 是 --> C["advisor.updateChunkTimeoutMs"]
 *     B -- 否 --> D{"llmHttp 其他超时项变化?"}
 *     C --> D
 *     D -- 是 --> E["chatClientRegistry.reload"]
 *     D -- 否 --> F["无副作用"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class ChatConfigChangedListener {

	private final ChatClientRegistry chatClientRegistry;

	/** 当前生效的 LlmRetryStreamAdvisor（重试 + chunkTimeout 热更新目标） */
	private final LlmRetryStreamAdvisor retryAdvisor;

	public ChatConfigChangedListener(ChatClientRegistry chatClientRegistry, LlmRetryStreamAdvisor retryAdvisor) {
		this.chatClientRegistry = chatClientRegistry;
		this.retryAdvisor = retryAdvisor;
	}

	/**
	 * 处理 chat 段配置变更事件：对 llmHttp 子段做 diff 触发对应副作用。
	 * <p>
	 * 同步执行（与 {@code BusinessConfigHolder.patchSegment} 同线程），保证副作用在 PATCH 返回前完成。 副作用失败不影响
	 * PATCH 写盘结果，异常被捕获记录 WARN 日志后吞掉。
	 * </p>
	 * @param event chat 段变更事件（previous + current 的 ChatSection）
	 */
	@EventListener
	public void onChatConfigChanged(ChatConfigChangedEvent event) {
		ChatSettings.LlmHttp prev = event.previous() != null ? event.previous().llmHttp() : null;
		ChatSettings.LlmHttp curr = event.current() != null ? event.current().llmHttp() : null;

		// 1. chunkTimeoutMs 变化：热更新 advisor 运行时字段（无需重建 ChatModel）
		Long prevChunk = prev != null ? prev.chunkTimeoutSeconds() : null;
		Long currChunk = curr != null ? curr.chunkTimeoutSeconds() : null;
		if (!Objects.equals(prevChunk, currChunk) && currChunk != null) {
			try {
				retryAdvisor.updateChunkTimeoutSecond(currChunk);
				log.info("[CONFIG-CHANGE] chunkTimeoutMs 已热更新: {} -> {}", prevChunk, currChunk);
			}
			catch (Exception e) {
				log.warn("[CONFIG-CHANGE] chunkTimeoutMs 热更新失败（不影响配置生效）: {}", e.getMessage(), e);
			}
		}

		// 2. llmHttp 其他超时项变化：重建 ChatModel/ChatClient（让 OkHttp/RestClient/WebClient 新超时生效；
		// ChatClientRegistry.reload() 内部先 reload ChatModelRegistry 再重建 ChatClient
		// 缓存，两端同步）
		if (!equalsExcludingChunkTimeout(prev, curr)) {
			try {
				chatClientRegistry.reload();
				log.info("[CONFIG-CHANGE] llmHttp 超时项变化，已重建 ChatModel/ChatClient: {} -> {}", prev, curr);
			}
			catch (Exception e) {
				log.warn("[CONFIG-CHANGE] ChatModel/ChatClient 重建失败（不影响配置生效）: {}", e.getMessage(), e);
			}
		}
	}

	/**
	 * 比较两份 LlmHttp 配置是否相等（排除 chunkTimeoutSeconds 字段，该字段由步骤 1 单独处理）。
	 * <p>
	 * ponytail: chunkTimeoutSeconds 已在步骤 1 处理（advisor 热更新），此处只关心 callTimeout （需重建
	 * ChatModel/ChatClient 才能生效）。null 视为相等（理论上 yml 默认必有值，仅防御性处理）。
	 * </p>
	 */
	private static boolean equalsExcludingChunkTimeout(ChatSettings.LlmHttp a, ChatSettings.LlmHttp b) {
		if (a == null && b == null) {
			return true;
		}
		if (a == null || b == null) {
			return false;
		}
		return Objects.equals(a.callTimeoutSeconds(), b.callTimeoutSeconds());
	}

}
