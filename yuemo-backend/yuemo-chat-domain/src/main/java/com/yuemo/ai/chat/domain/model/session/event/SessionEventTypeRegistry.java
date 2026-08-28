package com.yuemo.ai.chat.domain.model.session.event;

import java.util.HashMap;
import java.util.Map;

/**
 * 会话事件类型注册中心。
 * <p>
 * 启动时通过反射扫描 {@link SessionEvent} 的 sealed permits 子类列表， 读取每个子类上的 {@link SessionEventType} 注解，
 * 自动建立 type 字符串 ↔ Class 的双向映射，供 {@link SessionEvent#type()} / {@link SessionEvent#durable()} 默认方法
 * 及 {@link com.yuemo.ai.chat.infrastructure.persistence.mapper.SessionEventMapper} 反序列化使用。
 * </p>
 * <p>
 * 新增事件类型时无需修改本类——只要新建 record 子类并贴上 {@link SessionEventType} 注解即可。 缺失注解会在静态初始化阶段
 * fail-fast 抛出 {@link IllegalStateException}，避免运行时才发现遗漏。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["静态初始化"] --> B["SessionEvent.getPermittedSubclasses()"]
 *     B --> C["遍历 32 个子类"]
 *     C --> D["读取 @SessionEventType 注解"]
 *     D --> E{"注解存在?"}
 *     E -- 否 --> F["抛 IllegalStateException"]
 *     E -- 是 --> G["建立 CLASS_TO_ENTRY 映射"]
 *     G --> H["建立 TYPE_TO_CLASS 映射"]
 *     H --> I["完成"]
 * ```
 * @formatter:on
 */
public final class SessionEventTypeRegistry {

	private static final Map<Class<? extends SessionEvent>, Entry> CLASS_TO_ENTRY;

	private static final Map<String, Class<? extends SessionEvent>> TYPE_TO_CLASS;

	private SessionEventTypeRegistry() {
	}

	static {
		CLASS_TO_ENTRY = new HashMap<>();
		TYPE_TO_CLASS = new HashMap<>();
		for (Class<?> clazz : SessionEvent.class.getPermittedSubclasses()) {
			SessionEventType anno = clazz.getAnnotation(SessionEventType.class);
			if (anno == null) {
				throw new IllegalStateException("事件类缺少 @SessionEventType 注解: " + clazz.getName());
			}
			@SuppressWarnings("unchecked")
			Class<? extends SessionEvent> eventClass = (Class<? extends SessionEvent>) clazz;
			CLASS_TO_ENTRY.put(eventClass, new Entry(anno.value(), anno.durable(), anno.stream()));
			TYPE_TO_CLASS.put(anno.value(), eventClass);
		}
	}

	/**
	 * 根据事件 Class 查询 type 字符串。
	 * @param clazz 事件实现类
	 * @return type 字符串
	 * @throws IllegalStateException 若该类未注册（理论上不会发生，sealed 子类全覆盖）
	 */
	public static String typeOf(Class<? extends SessionEvent> clazz) {
		Entry entry = CLASS_TO_ENTRY.get(clazz);
		if (entry == null) {
			throw new IllegalStateException("未注册的事件类: " + clazz.getName());
		}
		return entry.type();
	}

	/**
	 * 根据事件 Class 查询 durable 标志。
	 * @param clazz 事件实现类
	 * @return 是否持久化到事件流
	 * @throws IllegalStateException 若该类未注册
	 */
	public static boolean durableOf(Class<? extends SessionEvent> clazz) {
		Entry entry = CLASS_TO_ENTRY.get(clazz);
		if (entry == null) {
			throw new IllegalStateException("未注册的事件类: " + clazz.getName());
		}
		return entry.durable();
	}

	/**
	 * 根据事件 Class 查询 stream 维度。
	 * @param clazz 事件实现类
	 * @return 事件归属的事件流维度
	 * @throws IllegalStateException 若该类未注册
	 */
	public static EventStream streamOf(Class<? extends SessionEvent> clazz) {
		Entry entry = CLASS_TO_ENTRY.get(clazz);
		if (entry == null) {
			throw new IllegalStateException("未注册的事件类: " + clazz.getName());
		}
		return entry.stream();
	}

	/**
	 * 根据 type 字符串查询事件 Class（反序列化用）。
	 * @param type type 字符串
	 * @return 事件实现类
	 * @throws IllegalArgumentException 若 type 未知
	 */
	public static Class<? extends SessionEvent> classOf(String type) {
		Class<? extends SessionEvent> clazz = TYPE_TO_CLASS.get(type);
		if (clazz == null) {
			throw new IllegalArgumentException("未知的事件类型: " + type);
		}
		return clazz;
	}

	private record Entry(String type, boolean durable, EventStream stream) {
	}

}
