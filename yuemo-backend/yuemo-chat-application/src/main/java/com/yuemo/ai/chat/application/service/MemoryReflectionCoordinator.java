package com.yuemo.ai.chat.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.application.util.LlmJsonExtractor;
import com.yuemo.ai.chat.domain.enums.BuiltinAgentId;
import com.yuemo.ai.chat.domain.enums.ChatMessageRole;
import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.executor.HiddenAgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveRequest;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 记忆反思协调器 —— 在回合结束后异步把「用户纠正信号」与「工具失败」反思成行为规则。
 * <p>
 * 对齐设计文档 GAP-4 的 L4 程序记忆（Reflexion / Compiled Memory）：把「用户纠正 / 任务失败」 反思提炼为行为规则
 * （{@link MemoryType#PROJECT_PITFALL}），改变后续行为而非仅存事实。与提取协调器分离 —— 反思是失败/纠正后的置后处理。
 * </p>
 * <p>
 * 信号采集（在 turn 结束钩子触发）：
 * <ul>
 * <li><b>用户纠正信号</b>：从用户输入用关键词识别（「不要用 X」「应该 Y」「别用 Z」等）</li>
 * <li><b>工具失败</b>：扫描本 turn 的 TOOL 消息文本，按失败标记识别（tool_ errorCode / 执行失败 / 权限拒绝 / 超时等）</li>
 * </ul>
 * </p>
 * <p>
 * 蒸馏：两者任一命中即调用 memory-reflector hidden agent，LLM 判定是否值得提炼为规则， 失败/无法解析则跳过（不新增故障面）。
 * <b>fire-and-forget</b>：在虚拟线程池异步执行，不影响主聊天流。
 * </p>
 */
@Component
@Slf4j
public class MemoryReflectionCoordinator implements DisposableBean {

	/** 纠错信号需要的最大匹配关键词数（任一命中即触发） */
	private static final int MAX_FAILURES_FEED = 3;

	/** 单条失败文本截断长度 */
	private static final int FAILURE_TEXT_MAX = 200;

	/** 工具失败文本标记（任一命中即视为失败） */
	private static final List<String> FAILURE_MARKERS = List.of("tool_", "执行失败", "Error:", "ERROR", "Exception", "拒绝访问",
			"权限不足", "denied", "permission", "timeout", "超时", "not found", "无法完成");

	/** 用户纠正信号关键词 */
	private static final List<String> CORRECTION_MARKERS = List.of("不要", "别用", "别再", "请改用", "应该用", "别这样", "不应该", "错了");

	private final MemoryOperations memoryOps;

	private final HiddenAgentExecutor hiddenAgentExecutor;

	private final ObjectMapper objectMapper;

	/** 额外日志端口：与主日志隔离的异步审计日志（记录 distillRule 等报错现场） */
	private final ExtraLogPort extraLogPort;

	private final ExecutorService executor = Executors
		.newThreadPerTaskExecutor(Thread.ofVirtual().name("memory-reflect-", 0).factory());

	public MemoryReflectionCoordinator(MemoryOperations memoryOps, HiddenAgentExecutor hiddenAgentExecutor,
			ObjectMapper objectMapper, ExtraLogPort extraLogPort) {
		this.memoryOps = memoryOps;
		this.hiddenAgentExecutor = hiddenAgentExecutor;
		this.objectMapper = objectMapper;
		this.extraLogPort = extraLogPort;
	}

	/**
	 * 回合结束时触发反思（异步 fire-and-forget）。
	 * @param userInput 本 turn 的用户输入
	 * @param messages 本 turn 的 LLM 视图消息（用于扫描工具失败），可为全量历史，内部过滤当前 turn
	 * @param workspaceId 当前工作区 ID（记忆作用域键）
	 * @param sessionId 当前会话 ID
	 * @param mainModel 主聊天模型选择器（供 hidden agent 解析模型）
	 */
	public void reflectOnTurn(String userInput, List<ChatContextMessage> messages, WorkspaceId workspaceId,
			SessionId sessionId, ModelSelector mainModel) {
		executor.submit(() -> doReflect(userInput, messages, workspaceId, sessionId, mainModel));
	}

	private void doReflect(String userInput, List<ChatContextMessage> messages, WorkspaceId workspaceId,
			SessionId sessionId, ModelSelector mainModel) {
		try {
			if (userInput == null || userInput.isBlank()) {
				return;
			}
			boolean hasCorrection = hasCorrectionSignal(userInput);
			List<String> failures = detectToolFailures(messages);
			if (!hasCorrection && failures.isEmpty()) {
				return;
			}

			String prompt = buildPrompt(userInput, hasCorrection, failures);
			ReflectResult result = distillRule(prompt, mainModel);

			if (result == null || result.content() == null || result.content().isBlank()) {
				log.debug("[MEMORY-REFLECT] 反思判定无值得记住的规则");
				return;
			}
			saveRule(result.content().trim(), result.importance(), workspaceId, sessionId);
		}
		catch (Exception e) {
			log.warn("[MEMORY-REFLECT] 反思处理失败，跳过（不新增故障面）: {}", e.getMessage());
		}
	}

	/** 检测用户纠正信号 */
	private boolean hasCorrectionSignal(String input) {
		String lower = input.toLowerCase();
		return CORRECTION_MARKERS.stream().anyMatch(lower::contains);
	}

	/**
	 * 扫描本 turn（最后一条 USER 消息之后）的 TOOL 消息，返回失败的工具「名: 信息」列表。
	 */
	private List<String> detectToolFailures(List<ChatContextMessage> messages) {
		if (messages == null || messages.isEmpty()) {
			return List.of();
		}
		// 找当前 turn 起点（最后一条 USER 消息）
		int start = 0;
		for (int i = messages.size() - 1; i >= 0; i--) {
			if (messages.get(i).role() == ChatMessageRole.USER) {
				start = i;
				break;
			}
		}
		List<String> failures = new ArrayList<>();
		for (int i = start; i < messages.size(); i++) {
			ChatContextMessage msg = messages.get(i);
			if (msg.role() != ChatMessageRole.TOOL || msg.toolResponses() == null) {
				continue;
			}
			for (ChatContextMessage.ToolResponseRef ref : msg.toolResponses()) {
				String data = ref.responseData();
				if (data != null && FAILURE_MARKERS.stream().anyMatch(data::contains)) {
					String text = data.length() > FAILURE_TEXT_MAX ? data.substring(0, FAILURE_TEXT_MAX) : data;
					failures.add(ref.name() + ": " + text);
					if (failures.size() >= MAX_FAILURES_FEED) {
						return failures;
					}
				}
			}
		}
		return failures;
	}

	private String buildPrompt(String userInput, boolean hasCorrection, List<String> failures) {
		var sb = new StringBuilder("【用户消息】\n").append(userInput).append('\n');
		sb.append("\n【纠正信号】\n").append(hasCorrection ? "检测到用户纠正信号" : "（无）").append('\n');
		sb.append("\n【工具失败】\n");
		if (failures.isEmpty()) {
			sb.append("（无）");
		}
		else {
			failures.forEach(f -> sb.append("- ").append(f).append('\n'));
		}
		return sb.toString();
	}

	/** 调用 memory-reflector hidden agent 提炼规则；失败/无法解析返回 null */
	private ReflectResult distillRule(String prompt, ModelSelector mainModel) {
		String raw = null;
		try {
			raw = hiddenAgentExecutor.execute(BuiltinAgentId.MEMORY_REFLECT.code(), prompt, mainModel);
			JsonNode root = objectMapper.readTree(LlmJsonExtractor.extract(raw));
			String content = root.path("content").asText(null);
			if (content == null || content.isBlank()) {
				return null;
			}
			Float importance = root.path("importance").isNumber() ? (float) root.path("importance").asDouble() : null;
			return new ReflectResult(content.trim(), importance);
		}
		catch (Exception e) {
			// 额外日志：异步记录 LLM 原始输出与报错现场（与主日志隔离，供排障），不阻塞本线程
			extraLogPort.record(MemoryReflectionCoordinator.class, "distillRule",
					"反思 LLM 输出 JSON 解析失败: error=" + e.getMessage() + ", raw=" + raw);
			log.warn("[MEMORY-REFLECT] 反思 LLM 调用/解析失败（跳过）: {}", e.getMessage());
			return null;
		}
	}

	/** 将提炼出的规则保存为记忆 */
	private void saveRule(String content, Float importance, WorkspaceId workspaceId, SessionId sessionId) {
		MemoryScope scope = workspaceId != null ? MemoryScope.PROJECT : MemoryScope.GLOBAL;
		try {
			memoryOps.save(new SaveRequest(content, MemoryType.PROJECT_PITFALL, scope, workspaceId, sessionId,
					List.of("reflection", "pitfall_" + MemoryType.PROJECT_PITFALL.name()), "TURN_REFLECTION",
					importance));
			log.info("[MEMORY-REFLECT] 已保存反思规则: {}", content);
		}
		catch (Exception e) {
			log.warn("[MEMORY-REFLECT] 保存反思规则失败: {}", e.getMessage());
		}
	}

	/** LLM 反思结果 */
	private record ReflectResult(String content, Float importance) {
	}

	@Override
	public void destroy() {
		executor.shutdown();
	}

}