package com.yuemo.ai.chat.infrastructure.ai.executor;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.executor.HiddenAgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatClientRegistry;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Hidden Agent 执行器实现（基于 Spring AI）。
 * <p>
 * 实现 {@link HiddenAgentExecutor} 端口，承接 compaction / title 等无工具、无 step、无 advisor 的
 * 单次 LLM 调用。与主对话流（{@code AgentStreamGateway}，含 advisor 链 + 工具 + step）并列：
 * 本执行器走独立 ChatClient（裸 client，不背 advisor），对主对话流完全隐藏--主对话 instructions
 * 不含 hidden agent 任何痕迹。
 * </p>
 * <p>
 * 依赖两个组件：
 * </p>
 * <ul>
 * <li>{@link AgentRegistry}：按 agentName 查 {@link AgentDefinition}（含 systemPrompt / model）</li>
 * <li>{@link ChatClientRegistry}：按 ModelSelector 取预构建的裸 ChatClient</li>
 * </ul>
 * <p>
 * 模型解析优先级（对齐原 {@code SpringAiContextCompactor.resolveCompactionChatClient} 语义）：
 * </p>
 * <ol>
 * <li>agent 自有 model（{@code agent.hasOwnModel()} + {@code agent.model()}） →
 * {@code chatClientRegistry.findByModelName(agent.model())}，命中即用</li>
 * <li>agent 无 model 或解析失败 → {@code mainModel}（非 null 时）</li>
 * <li>{@code mainModel} 也为 null → {@code chatClientRegistry.getChatClient(null)} 默认模型</li>
 * </ol>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     IN["输入: agentName + userPrompt + mainModel"]
 *     IN --> A1["AgentRegistry.findByName(agentName)"]
 *     A1 --> A2{agent 存在?}
 *     A2 -->|是| A3["systemPrompt = agent.systemPrompt()"]
 *     A2 -->|否| A4["抛 IllegalStateException 快速失败"]
 *     A3 --> B1["resolveChatClient(agent, mainModel)"]
 *
 *     B1 --> B2{agent.hasOwnModel()?}
 *     B2 -->|是| B3["findByModelName(agent.model())"]
 *     B3 --> B4{命中?}
 *     B4 -->|是| B5["getChatClient(selector)"]
 *     B4 -->|否| B6["log.warn + 走回退"]
 *     B2 -->|否| B7{mainModel != null?}
 *     B6 --> B7
 *     B7 -->|是| B8["getChatClient(mainModel)"]
 *     B7 -->|否| B9["getChatClient(null) 默认模型"]
 *     B5 --> C1
 *     B8 --> C1
 *     B9 --> C1
 *
 *     C1["构造消息: SystemMessage(systemPrompt) + UserMessage(userPrompt)"]
 *     C1 --> C2["chatClient.prompt().messages(...).stream().content()"]
 *     C2 --> C3["doOnNext(aggregated::append) 仅内存累积，不推送 delta"]
 *     C3 --> C4["blockLast() 阻塞至流完成"]
 *     C4 --> OUT["返回 aggregated.toString()"]
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
@Slf4j
@Component
public class SpringAiHiddenAgentExecutor implements HiddenAgentExecutor {

	private final ChatClientRegistry chatClientRegistry;

	private final AgentRegistry agentRegistry;

	private final ExtraLogPort extraLogPort;

	public SpringAiHiddenAgentExecutor(ChatClientRegistry chatClientRegistry, AgentRegistry agentRegistry,
			ExtraLogPort extraLogPort) {
		this.chatClientRegistry = chatClientRegistry;
		this.agentRegistry = agentRegistry;
		this.extraLogPort = extraLogPort;
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * 实现要点：
	 * </p>
	 * <ul>
	 * <li>agent 未注册时快速失败抛 {@link IllegalStateException}（内置 hidden agent 必须存在， 不静默降级）</li>
	 * <li>模型解析优先 agent 自有 model，回退 {@code mainModel}，再回退默认模型</li>
	 * <li>使用裸 ChatClient（无 advisor / 无工具），流式调用 + {@code blockLast} 阻塞</li>
	 * <li>仅内存累积聚合完整文本，不增量推送 delta（压缩是后台任务，用户无需看 summary 实时生成进度， 对齐 opencode 做法；且避免高频
	 * delta 灌入全局 sink 导致 buffer 溢出）</li>
	 * </ul>
	 */
	@Override
	public String execute(String agentName, String userPrompt, ModelSelector mainModel) {
		// 1. 从 AgentRegistry 按 agentName 查 AgentDefinition（必须存在，未注册快速失败）
		AgentDefinition agent = agentRegistry.findByName(agentName)
			.orElseThrow(() -> new IllegalStateException("hidden agent 未注册: " + agentName));
		String systemPrompt = agent.systemPrompt();

		// 2. 解析 ChatClient（agent 自有 model 优先，回退 mainModel，再回退默认）
		ChatClient chatClient = resolveChatClient(agent, mainModel);

		// 3. 构造消息：SystemMessage + UserMessage
		List<Message> messages = List.of(new SystemMessage(systemPrompt), new UserMessage(userPrompt));

		// 4. 流式调用 LLM：blockLast 阻塞聚合完整文本，不增量推送 delta
		// ponytail: 压缩是后台任务，用户无需看 summary 实时生成进度（对齐 opencode 做法），
		// 且避免高频 delta 灌入全局 sink 导致 buffer 溢出（doOnNext 同步 publish 打断背压链路）。
		StringBuilder aggregated = new StringBuilder();
		chatClient.prompt().messages(messages).stream().content().doOnNext(aggregated::append).blockLast();
		String content = aggregated.toString();

		// 记录到额外日志系统（异步不阻塞），便于调试/审计 hidden agent 每次调用的输入与压缩结果
		extraLogPort.record(this.getClass(), "execute", appendLine("agentName=" + agentName)
				+ appendLine("userPrompt=" + userPrompt) + appendLine("compactedContent=" + content));

		return content;
	}

	/** 拼接一行并补换行（可读性优先） */
	private static String appendLine(String s) {
		return s + System.lineSeparator();
	}

	/**
	 * 解析 hidden agent 的 ChatClient。
	 * <p>
	 * 模型解析优先级（与原 {@code SpringAiContextCompactor.resolveCompactionChatClient} 对齐）：
	 * </p>
	 * <ol>
	 * <li>agent 自有 model（{@code agent.hasOwnModel()}） →
	 * {@code chatClientRegistry.findByModelName(agent.model())}，命中即用</li>
	 * <li>agent 无 model 或 model 未注册（log.warn 后回退）→ 用 {@code mainModel}</li>
	 * <li>{@code mainModel} 为 null → {@code chatClientRegistry.getChatClient(null)}
	 * 返回默认模型</li>
	 * </ol>
	 * <p>
	 * 注意：{@code ChatClientRegistry.getChatClient(null)} 已支持 null 参数，内部走
	 * {@code resolveSelector(null)} 解析为默认模型，无需调用方判空。
	 * </p>
	 * @param agent hidden agent 定义，可为 null（未注册时）
	 * @param mainModel 主聊天当前模型，agent 未配 model 或解析失败时回退到此；null 表示用默认模型
	 * @return 解析出的裸 ChatClient
	 */
	private ChatClient resolveChatClient(AgentDefinition agent, ModelSelector mainModel) {
		if (agent != null && agent.hasOwnModel()) {
			Optional<ModelSelector> selector = chatClientRegistry.findByModelName(agent.model());
			if (selector.isPresent()) {
				return chatClientRegistry.getChatClient(selector.get());
			}
			log.warn("[hidden-agent] agent {} model 未注册: {}，回退主模型", agent.name(), agent.model());
		}
		// mainModel 非空用它，否则 getChatClient(null) 内部解析为默认模型
		return chatClientRegistry.getChatClient(mainModel);
	}

}
