package com.yuemo.ai.chat.domain.constants;

/**
 * 压缩相关协议常量。
 *
 * <p>
 * 集中存放压缩流程中跨层共享的协议级魔法值。压缩策略参数（token 阈值、recent 保留条数）已迁移到 yml 配置
 * （{@code yuemo.chat.compaction.*}），此处仅保留无法外部化的内部协议常量。
 * </p>
 *
 * <p>
 * <b>当前常量清单</b>：
 * <ul>
 * <li>{@link #COMPACTION_PREFIX} - 压缩摘要消息文本前缀（MessageStore 写入时打头，SpringAiContextCompactor
 * 读取旧摘要时剥离）</li>
 * <li>{@link #DEFAULT_CACHE_TTL_MINUTES} - Layer 1 微压缩缓存 TTL 兜底值</li>
 * <li>{@link #COMPACTION_SUMMARY_PREFIX} -
 * 压缩摘要记忆（SESSION_SUMMARY）内容前缀（MemoryCompactionHookImpl 写入时打头，存量修复截断时对齐）</li>
 * <li>{@link #COMPACTION_ID_POINTER_OPEN} - 压缩摘要记忆内的 compactionId 指针行前缀（追加于内容尾部，
 * 截断/修复时必须保留，供下次压缩判断）</li>
 * <li>{@link #SUMMARY_TRUNCATE_SUFFIX} - 压缩摘要记忆截断标记（超限截断时附在尾部，告知完整摘要以消息历史为准）</li>
 * </ul>
 * </p>
 */
public final class CompactionConstants {

	/**
	 * 压缩摘要消息文本前缀。
	 * <p>
	 * {@code MessageStore.replaceByCompaction} 写入的 compaction 消息文本以此前缀打头，
	 * {@code SpringAiContextCompactor.resolveBoundary} 取 previousSummary 时剥离此前缀，
	 * 避免冗余的引导文本注入 {@code <previous-summary>} 标签。
	 * </p>
	 */
	public static final String COMPACTION_PREFIX = "以下是之前对话的历史摘要：\n\n";

	/** 缓存 TTL 默认值（分钟），Layer 1 微压缩的缓存冷热判断兜底（yml 未配置时使用，对齐 Claude Code 1h 缓存 TTL） */
	public static final int DEFAULT_CACHE_TTL_MINUTES = 60;

	/** 压缩摘要记忆（SESSION_SUMMARY）内容前缀 */
	public static final String COMPACTION_SUMMARY_PREFIX = "[压缩摘要] ";

	/** 压缩摘要记忆内的 compactionId 指针行前缀（尾随「id + ]」构成完整指针行） */
	public static final String COMPACTION_ID_POINTER_OPEN = "\n[compactionId: ";

	/** 压缩摘要记忆截断标记 —— 告知该记忆仅为截断片段，完整摘要以消息历史为准 */
	public static final String SUMMARY_TRUNCATE_SUFFIX = "\n……（摘要过长已截断，完整摘要以消息历史为准）";

	private CompactionConstants() {
		// 防止实例化
	}

}
