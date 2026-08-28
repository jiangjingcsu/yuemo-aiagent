package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;

import org.springframework.stereotype.Component;

/**
 * 记忆索引段拼装器（MEMORY_INDEX）。
 * <p>
 * <b>USER 通道稳定注入段</b>：将全量 ACTIVE 记忆索引（GLOBAL + 当前工作区 PROJECT）注入 user 消息 （位于
 * {@link UserSectionKey#MEMORY} 使用说明之后、环境段之前），作为 LLM 的长期知识参考。
 * 记忆<b>内容</b>与<b>使用说明</b>分离：说明段是稳定文本（{@code MemoryInstructionsSectionProvider}），
 * 本段承载可变记忆数据。
 * </p>
 * <p>
 * <b>KV 缓存友好设计</b>：注入采用「全量 + 确定性排序 + 绝对日期」：
 * </p>
 * <ul>
 * <li><b>全量注入</b>：不再做 top-N 截断——记忆总量由后台巩固（蒸馏合并 + 取代扫描）控制在阈值之下，
 * 全量注入使注入内容稳定（截断会因优先级随时间变化导致每 turn 注入集合漂移）</li>
 * <li><b>确定性排序</b>：按 {@link Memory#createdAt()} 升序 + id 兜底（{@code listActiveIndex} 已保证），
 * 记忆内容未变 → 索引字节不变，user 消息前缀 KV 缓存可命中</li>
 * <li><b>绝对日期</b>：展示创建/更新绝对日期而非「N 天前」相对天数，避免同一记忆因时间流逝产出不同字节</li>
 * </ul>
 * <p>
 * <b>产出条件</b>：记忆未启用或 embedding 不可达时（{@link ToolReachabilityPort#current()}）不产出本段，
 * 与记忆工具被过滤、{@code MemoryInstructionsSectionProvider} 同源策略。
 * </p>
 */
@Component
public class MemoryIndexSectionProvider implements PromptSectionProvider {

	/** 段落 markdown 顶级标题（标题后空一行，对齐 PromptSectionProvider 格式规范） */
	private static final String INDEX_HEADER = "# 记忆索引\n\n";

	/** 记忆上下文围栏开标签（对齐 hermes，隔离「记忆背景」与「对话历史/用户指令」） */
	private static final String MEMORY_CONTEXT_OPEN = "<memory-context>";

	/** 记忆上下文围栏闭标签 */
	private static final String MEMORY_CONTEXT_CLOSE = "</memory-context>";

	/**
	 * 围栏系统说明 —— 明确告知模型这是系统注入的持久记忆背景，NOT 用户输入，权威参考语义。
	 */
	private static final String MEMORY_CONTEXT_NOTE = "[System note: 以下是全量记忆索引（按创建时间升序），" + "作为长期知识参考，引用前请结合当前代码验证。]";

	/** 单行最大字符数（超出截断，控制索引体积） */
	private static final int MAX_LINE_LEN = 150;

	private final MemoryOperations memoryOperations;

	private final ToolReachabilityPort reachabilityPort;

	public MemoryIndexSectionProvider(MemoryOperations memoryOperations, ToolReachabilityPort reachabilityPort) {
		this.memoryOperations = memoryOperations;
		this.reachabilityPort = reachabilityPort;
	}

	@Override
	public SectionKey sectionKey() {
		return UserSectionKey.MEMORY_INDEX;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		// 记忆不可用（未启用或 embedding 不可达）时不产出本段，与记忆工具被过滤、使用说明段同源
		if (!reachabilityPort.current().memoryReachable()) {
			return List.of();
		}
		List<Memory> memories = memoryOperations.listActiveIndex(ctx.workspace().id());
		if (memories.isEmpty()) {
			return List.of();
		}
		String lines = formatIndex(memories);
		String text = INDEX_HEADER + MEMORY_CONTEXT_OPEN + '\n' + MEMORY_CONTEXT_NOTE + "\n\n" + lines + '\n'
				+ MEMORY_CONTEXT_CLOSE;
		return List.of(new PromptSection(UserSectionKey.MEMORY_INDEX, text));
	}

	/**
	 * 将记忆列表格式化为索引行（listActiveIndex 已按 createdAt 升序 + id 兜底确定性排序）。
	 * <p>
	 * 每行格式：{@code [创建日期] [ID: xxx] [类型] 内容（更新于 更新日期）}。日期使用绝对日期（系统时区）， 避免相对天数随时间漂移导致缓存失效。
	 * </p>
	 */
	private String formatIndex(List<Memory> memories) {
		return memories.stream()
			.map(m -> "[" + localDate(m.createdAt()) + "] [ID: " + m.id().value() + "] [" + m.type().name() + "] "
					+ truncate(m.content()) + "（更新于 " + localDate(m.updatedAt() != null ? m.updatedAt() : m.createdAt())
					+ "）")
			.collect(Collectors.joining("\n"));
	}

	/** Instant → 系统时区绝对日期（yyyy-MM-dd） */
	private static String localDate(Instant instant) {
		return instant.atZone(ZoneId.systemDefault()).toLocalDate().toString();
	}

	/** 截断到单行最大字符数 */
	private static String truncate(String content) {
		if (content == null) {
			return "";
		}
		return content.length() <= MAX_LINE_LEN ? content : content.substring(0, MAX_LINE_LEN) + '…';
	}

}
