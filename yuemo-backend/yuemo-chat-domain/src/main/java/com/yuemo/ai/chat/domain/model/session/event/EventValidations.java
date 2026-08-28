package com.yuemo.ai.chat.domain.model.session.event;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 事件字段校验工具方法（包级私有，仅 event 包内复用）。
 * <p>
 * 为 {@link SessionEvent} 各子类的 compact constructor 提供统一的校验原语，避免每个 record 重复 写
 * {@code Objects.requireNonNull} + {@code isBlank} 样板。所有方法均在校验失败时抛出带字段名的异常， 便于定位问题字段。
 * </p>
 * <p>
 * 异常类型约定：
 * </p>
 * <ul>
 * <li>null 值 → {@link NullPointerException}（带「字段名 不能为空」消息）</li>
 * <li>空白字符串/非法值 → {@link IllegalArgumentException}（带「字段名 不能为空白」消息）</li>
 * </ul>
 *
 * @author yuemo
 */
final class EventValidations {

	private EventValidations() {
	}

	/**
	 * 要求非 null，校验失败抛 {@link NullPointerException} 带字段名。
	 * @param value 待校验值
	 * @param fieldName 字段名（用于异常消息）
	 * @return 非 null 的原值
	 */
	static <T> T requireNonNull(T value, String fieldName) {
		return Objects.requireNonNull(value, fieldName + " 不能为空");
	}

	/**
	 * 要求非 null 且非 blank，校验失败抛 {@link NullPointerException} 或
	 * {@link IllegalArgumentException}。
	 * @param value 待校验字符串
	 * @param fieldName 字段名（用于异常消息）
	 * @return 校验通过的字符串
	 */
	static String requireNonBlank(String value, String fieldName) {
		Objects.requireNonNull(value, fieldName + " 不能为空");
		if (value.isBlank()) {
			throw new IllegalArgumentException(fieldName + " 不能为空白");
		}
		return value;
	}

	/**
	 * 要求 Map 非 null，返回不可变拷贝。
	 * <p>
	 * 注意：{@link Map#copyOf} 不允许 null key 或 null value，若原始数据含 null 元素会抛 NPE。
	 * </p>
	 * @param value 待校验 Map
	 * @param fieldName 字段名（用于异常消息）
	 * @return 不可变 Map 拷贝
	 */
	static <K, V> Map<K, V> requireNonNullMap(Map<K, V> value, String fieldName) {
		Objects.requireNonNull(value, fieldName + " 不能为空");
		return Map.copyOf(value);
	}

	/**
	 * 允许 null 的 Map 兜底为空 Map 后返回不可变拷贝。
	 * <p>
	 * 适用于 Javadoc 标注「可 null」或旧数据兼容场景的 Map 字段。
	 * </p>
	 * @param value 待校验 Map，可为 null
	 * @return 不可变 Map 拷贝（null 输入返回空 Map）
	 */
	static <K, V> Map<K, V> nullableMapToEmpty(Map<K, V> value) {
		return value == null ? Map.of() : Map.copyOf(value);
	}

	/**
	 * 要求 List 非 null，返回不可变拷贝。
	 * @param value 待校验 List
	 * @param fieldName 字段名（用于异常消息）
	 * @return 不可变 List 拷贝
	 */
	static <E> List<E> requireNonNullList(List<E> value, String fieldName) {
		Objects.requireNonNull(value, fieldName + " 不能为空");
		return List.copyOf(value);
	}

	/**
	 * 允许 null 的 List 兜底为空 List 后返回不可变拷贝。
	 * <p>
	 * 适用于 Javadoc 标注「可 null」或旧数据兼容场景的 List 字段。
	 * </p>
	 * @param value 待校验 List，可为 null
	 * @return 不可变 List 拷贝（null 输入返回空 List）
	 */
	static <E> List<E> nullableListToEmpty(List<E> value) {
		return value == null ? List.of() : List.copyOf(value);
	}

	/**
	 * 要求 Set 非 null，返回不可变拷贝。
	 * @param value 待校验 Set
	 * @param fieldName 字段名（用于异常消息）
	 * @return 不可变 Set 拷贝
	 */
	static <E> Set<E> requireNonNullSet(Set<E> value, String fieldName) {
		Objects.requireNonNull(value, fieldName + " 不能为空");
		return Set.copyOf(value);
	}

	/**
	 * 要求 int 值 ≥ 指定阈值，否则抛 {@link IllegalArgumentException}。
	 * @param value 待校验值
	 * @param min 最小值（含）
	 * @param fieldName 字段名（用于异常消息）
	 * @return 校验通过的值
	 */
	static int requireMin(int value, int min, String fieldName) {
		if (value < min) {
			throw new IllegalArgumentException(fieldName + " 不能小于 " + min + "，实际值: " + value);
		}
		return value;
	}

	/**
	 * 要求 long 值 ≥ 指定阈值，否则抛 {@link IllegalArgumentException}。
	 * @param value 待校验值
	 * @param min 最小值（含）
	 * @param fieldName 字段名（用于异常消息）
	 * @return 校验通过的值
	 */
	static long requireMin(long value, long min, String fieldName) {
		if (value < min) {
			throw new IllegalArgumentException(fieldName + " 不能小于 " + min + "，实际值: " + value);
		}
		return value;
	}

	/**
	 * 要求 long 值 > 指定阈值（严格大于），否则抛 {@link IllegalArgumentException}。
	 * @param value 待校验值
	 * @param exclusiveMin 排除下界（值必须严格大于此值）
	 * @param fieldName 字段名（用于异常消息）
	 * @return 校验通过的值
	 */
	static long requireGreaterThan(long value, long exclusiveMin, String fieldName) {
		if (value <= exclusiveMin) {
			throw new IllegalArgumentException(fieldName + " 必须大于 " + exclusiveMin + "，实际值: " + value);
		}
		return value;
	}

}
