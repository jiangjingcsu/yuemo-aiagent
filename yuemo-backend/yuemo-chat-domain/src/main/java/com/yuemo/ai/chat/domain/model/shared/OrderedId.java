package com.yuemo.ai.chat.domain.model.shared;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 有序 ID 生成器。
 * <p>
 * ascending: 基于时间戳升序，同毫秒内计数器递增，保证全局有序。 descending: Long.MAX_VALUE - 时间戳，字符串排序即时间倒序（用于
 * SessionId，列表查询天然倒序）。
 * </p>
 * <p>
 * ponytail: 64位整数 Base36 编码，紧凑且字典序与数值序一致（同位数时）。 天花板：单进程内有序，多实例部署时计数器不共享，需要外部协调。
 * </p>
 */
public final class OrderedId {

	/** Base36 编码基数（[0-9a-z]） */
	private static final int RADIX_BASE36 = 36;

	private static final AtomicLong COUNTER = new AtomicLong(0);

	private OrderedId() {
	}

	/** 升序 ID：时间戳(毫秒) + 计数器，Base36 编码，用 "-" 分隔 */
	public static String ascending() {
		long timestamp = System.currentTimeMillis();
		long count = COUNTER.incrementAndGet();
		return Long.toString(timestamp, RADIX_BASE36) + "-" + Long.toString(count, RADIX_BASE36);
	}

	/**
	 * 降序 ID：反转时间戳 + 反转计数器，使字符串排序为时间倒序。
	 * <p>
	 * counter 部分用 {@code Long.MAX_VALUE - COUNTER.incrementAndGet()} 实现"递减"， 保证同毫秒内后生成的
	 * ID 字符串排序在前（与 {@link #ascending()} 的"同毫秒内递增"语义对偶）。
	 * </p>
	 * <p>
	 * 天花板：counter 接近 {@code Long.MAX_VALUE} 时反转后的字符串位数会缩短， 但实际使用中 counter
	 * 不会增长到该量级，可视为无问题；若需彻底保证可加 leftPad 固定长度。
	 * </p>
	 */
	public static String descending() {
		long timestamp = System.currentTimeMillis();
		long reversed = Long.MAX_VALUE - timestamp;
		long reversedCount = Long.MAX_VALUE - COUNTER.incrementAndGet();
		return Long.toString(reversed, RADIX_BASE36) + "-" + Long.toString(reversedCount, RADIX_BASE36);
	}

}
