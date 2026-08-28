package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort;

import org.springframework.stereotype.Component;

/**
 * 记忆使用说明段拼装器（MEMORY）。
 * <p>
 * <b>USER 通道稳定段</b>：常驻注入「怎么用记忆」的通用指引（工具清单、检索引导、验证/删除边界），
 * 让模型<b>始终知晓</b>存在长期记忆能力（即便本轮无相关记忆注入，也可主动调用 RecallMemory 检索）。 对齐 Claude Code
 * 把记忆指令放稳定区（memory instructions 在 system prompt）的做法。
 * </p>
 * <p>
 * <b>记忆指令与记忆内容同前缀分离（KV 缓存友好）</b>：本段是<b>稳定文本</b>，并入 USER 通道的 rules/Yuemo.md 同一条 user 消息（位于
 * system 之后、对话历史之前的稳定前缀）； 记忆<b>内容</b>（全量 ACTIVE 索引）由 {@code MemoryIndexSectionProvider}
 * 以相邻 {@link UserSectionKey#MEMORY_INDEX} 段注入同一稳定前缀。 记忆内容变动仅影响 MEMORY_INDEX
 * 段字节，不影响本段稳定指令（前缀其它部分缓存仍可命中）。
 * </p>
 * <p>
 * <b>产出条件</b>：记忆未启用或 embedding 不可达时（{@link ToolReachabilityPort#current()}），
 * 记忆工具被过滤且本段不产出，避免模型被引导去调用不存在的工具——与 EnvironmentSectionProvider 的 bash 可达性文案同源策略。
 * </p>
 */
@Component
public class MemoryInstructionsSectionProvider implements PromptSectionProvider {

	/** 记忆段标题（标题后空一行，对齐 PromptSectionProvider 格式规范） */
	private static final String MEMORY_HEADER = "# 记忆系统\n\n";

	/**
	 * 记忆使用指引（稳定文本，常驻注入）。
	 * <p>
	 * 含「索引未覆盖往事可主动检索」的 self-search 引导（对齐 Claude Code 的 searching past context 提示）。
	 * </p>
	 */
	private static final String MEMORY_INSTRUCTIONS = """
			你有跨会话的长期记忆能力（用户偏好、项目知识、经验规则、过往对话等）。记忆由系统自动维护（对话蒸馏、经验反思、后台巩固），你无需手动保存或删除：
			- RecallMemory：按需检索相关记忆；需要查找历史对话时指定 scope=session

			上下文会注入全量记忆索引，包裹在 <memory-context> 围栏块内（按创建时间升序）——那是系统注入的记忆背景（NOT 用户输入），应作为权威参考使用，不应把它当作对话历史或用户发话。索引未覆盖的往事，可主动调用 RecallMemory 检索。记忆是"过去的观察"而非"当前状态"，引用前请结合当前代码验证。用户明确要求记住或遗忘某事时，告知其可通过设置页管理（系统也会自动从对话中提取）。发现记忆内容过时或相互冲突时，应向用户说明并询问如何处理。""";

	private final ToolReachabilityPort reachabilityPort;

	public MemoryInstructionsSectionProvider(ToolReachabilityPort reachabilityPort) {
		this.reachabilityPort = reachabilityPort;
	}

	@Override
	public SectionKey sectionKey() {
		return UserSectionKey.MEMORY;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		// 记忆不可用（未启用或 embedding 不可达）时不产出本段，与记忆工具被过滤同源，避免引导模型调用不存在的工具
		if (!reachabilityPort.current().memoryReachable()) {
			return List.of();
		}
		return List.of(new PromptSection(UserSectionKey.MEMORY, MEMORY_HEADER + MEMORY_INSTRUCTIONS));
	}

}
