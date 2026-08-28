package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.List;

/**
 * 系统提示词容器 —— ChatContext 5 个内部组件之一。
 * <p>
 * <b>职责</b>：持有 {@link PromptChannel#SYSTEM} 通道的 {@link PromptSection} 列表，agent/model 切换时更新。
 * </p>
 * <p>
 * <b>角色定位</b>：
 * </p>
 * <ul>
 * <li>不参与事件流（系统提示词不是事件）</li>
 * <li>构造时由 {@link ChatContext} 内部初始化 + 切换 agent/model 时更新</li>
 * <li>提供给 Converter 拼接为 Spring AI system 段</li>
 * <li><b>写入路径单一</b>：仅 {@link #initialize} / {@link #reload} 两个 mutator，由 Assembler 在 turn 开始或
 * agent/model 切换时调用。运行时不再支持 upsert——所有段（含 HIDDEN_TOOLS 等动态段）必须由 Assembler 在组装阶段产出，
 * 避免写入路径散落到 application 层各处。</li>
 * </ul>
 * <p>
 * <b>线程安全</b>：{@code volatile} 不可变快照模式（与 {@link ToolWhitelistHolder}/{@link RuntimeHolder}
 * 对齐），单写多读场景下无需锁。reload 整体替换 {@code volatile} 引用，读取方拿到的是不可变
 * {@code List.copyOf} 快照。
 * </p>
 * <p>
 * 选 {@code volatile} 而非 {@code synchronized}/{@link ReentrantLock}：临界区仅内存替换 + List.copyOf，
 * 单写多读模式下 volatile 即可保证可见性，且彻底消除锁，避免虚拟线程 pinning 风险。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant CC as ChatContext
 *     participant SPS as SystemPromptStore
 *
 *     CC->>SPS: new + initialize(sections)
 *     Note over SPS: sections = sections
 *
 *     CC->>SPS: reload(newSections)
 *     Note over SPS: sections 替换为 newSections
 *
 *     CC->>SPS: sections()
 *     SPS-->>CC: List&lt;PromptSection&gt;
 * ```
 * @formatter:on
 */
final class SystemPromptStore {

	/**
	 * 系统提示词分段列表（SYSTEM 通道，按 {@link SectionKey#order()} 排序后参与 prefix caching）。
	 * <p>
	 * volatile 保证可见性，整体替换式写入：reload/initialize 时用 {@link List#copyOf} 构造不可变快照后整体替换引用，
	 * 读取方拿到的就是不可变快照。
	 * </p>
	 */
	private volatile List<PromptSection> sections = List.of();

	/**
	 * session 创建时一次性初始化。
	 * @param initial 初始系统提示词分段，null 视为空列表
	 */
	public void initialize(List<PromptSection> initial) {
		this.sections = initial != null ? List.copyOf(initial) : List.of();
	}

	/**
	 * agent/model 切换时重新加载（替换式）。
	 * @param newSections 新系统提示词分段，null 视为清空
	 */
	public void reload(List<PromptSection> newSections) {
		this.sections = newSections != null ? List.copyOf(newSections) : List.of();
	}

	/**
	 * 返回当前系统提示词分段（不可变快照）。
	 * <p>
	 * volatile 读，无需加锁。返回值即内部不可变快照引用，可直接使用。
	 * </p>
	 * @return 不可变视图
	 */
	public List<PromptSection> sections() {
		return sections;
	}

}
