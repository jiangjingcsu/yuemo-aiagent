package com.yuemo.ai.chat.application.content;

import java.util.Set;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.application.service.YuemoChatContextAssemblerImpl;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.chatcontext.RequestRuntime;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.application.service.YuemoChatContextAssemblerImpl.PromptSectionsResult;

import lombok.extern.slf4j.Slf4j;

/**
 * 内容变更协调者 —— 在 LLM 请求前驱动动态感知并重拼 ChatContext 双通道 prompt。
 * <p>
 * 由 {@code OrchestratorStreamCallbacks} 在 {@code onStepStart}（等价
 * {@code doBeforeStream}、取消息前）调用 {@link #refreshIfChanged(RequestRuntime, ChatContext)}：
 * </p>
 * <ol>
 * <li>内部调
 * {@link ContentChangeGauge#refreshIfChanged(Workspace, java.util.function.Consumer)}
 * 对五类内容做惰性指纹校验， 变化者 reload 各 Registry/Provider 缓存</li>
 * <li>有变化时复用 {@link YuemoChatContextAssemblerImpl#rebuildForContentChange} 重建 SYSTEM+USER
 * 两通道 prompt sections，并调 {@link ChatContext#rebuildPromptSections} 整体替换两个
 * PromptStore</li>
 * </ol>
 * <p>
 * <b>保证本次调用即用最新内容</b>：重拼与替换在 {@code onStepStart} 内同一线程串行完成，先于
 * {@code currentContextMessages()} 取消息，LLM 本次调用即拿到最新。reload 各源与 PromptStore 替换均基于
 * volatile + ConcurrentHashMap，无锁安全（桌面端多 session 并发也不阻塞）。
 * </p>
 * <p>
 * <b>不广播事件</b>：更新后的内容随本 step 即被 {@code currentContextMessages()} 体现，无需额外通知（设计文档 §11.3）。
 * </p>
 */
@Component
@Slf4j
public class ContentReloadCoordinator {

	private final ContentChangeGauge changeGauge;

	private final YuemoChatContextAssemblerImpl contextAssembler;

	public ContentReloadCoordinator(ContentChangeGauge changeGauge, YuemoChatContextAssemblerImpl contextAssembler) {
		this.changeGauge = changeGauge;
		this.contextAssembler = contextAssembler;
	}

	/**
	 * 驱动内容动态感知，变化则重拼并替换 ChatContext 双通道 prompt。
	 * @param runtime 当前会话运行时元数据（workspace/agent/subagentDepth）
	 * @param toolMode 当前会话工具管理模式（经 {@code StreamCallbacks.toolMode()} 取得）
	 * @param chatContext 当前会话 ChatContext（重拼结果替换进其 SYSTEM/USER 两通道 PromptStore）
	 */
	public void refreshIfChanged(RequestRuntime runtime, ToolMode toolMode, ChatContext chatContext) {
		changeGauge.refreshIfChanged(runtime.workspace(), type -> rebuildSections(runtime, toolMode, chatContext));
	}

	/** 用当前 runtime 重建双通道 sections 并替换进 ChatContext。 */
	private void rebuildSections(RequestRuntime runtime, ToolMode toolMode, ChatContext chatContext) {
		AgentDefinition agent = runtime.agent();
		Set<String> allowed = chatContext.allowedToolNames();
		PromptSectionsResult result = contextAssembler.rebuildForContentChange(runtime.workspace(), agent,
				runtime.subagentDepth(), toolMode, allowed);
		chatContext.rebuildPromptSections(result.systemSections(), result.userSections());
		log.info("[CONTENT-RELOAD] 内容变更，已重拼 ChatContext SYSTEM/USER 双通道提示词");
	}

}