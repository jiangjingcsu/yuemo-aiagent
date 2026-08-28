package com.yuemo.ai.chat.domain.constants;

/**
 * Turn 分页相关常量。
 *
 * <p>
 * 集中存放按 turn 分页查询的协议级参数。turn 是比消息更粗的聚合粒度， 默认/上限值按业务直觉设为比消息级更小（一个 turn 通常含 2~N 条消息）。
 * </p>
 *
 * <p>
 * <b>当前常量清单</b>：
 * <ul>
 * <li>{@link #DEFAULT_TURN_LIMIT} - 默认 turn 分页大小（limit &lt;= 0 时回退）</li>
 * <li>{@link #MAX_TURN_LIMIT} - 最大 turn 分页大小（limit 超出时收敛）</li>
 * </ul>
 * </p>
 */
public final class TurnPaginationConstants {

	/** 默认 turn 分页大小（limit &lt;= 0 时回退到此值） */
	public static final int DEFAULT_TURN_LIMIT = 20;

	/** 最大 turn 分页大小（limit 超出时收敛到此值，防止单次查询拉取过多） */
	public static final int MAX_TURN_LIMIT = 50;

	private TurnPaginationConstants() {
		// 防止实例化
	}

}
