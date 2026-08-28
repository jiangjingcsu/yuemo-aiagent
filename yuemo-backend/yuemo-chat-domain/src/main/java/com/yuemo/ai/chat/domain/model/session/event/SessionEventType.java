package com.yuemo.ai.chat.domain.model.session.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 会话事件类型注解。
 * <p>
 * 标注在 {@link SessionEvent} 的 record 子类上，声明其 type 字符串（序列化标识） 与 durable 标志（是否持久化到事件流）。 由
 * {@link SessionEventTypeRegistry} 在启动时反射扫描 sealed permits 自动读取， 建立 type↔Class 双向映射，无需在
 * Mapper 中手动注册。
 * </p>
 * <p>
 * 使用示例：
 * </p>
 * <pre>
 * &#64;SessionEventType(SessionEventTypes.AGENT_SWITCHED)  // durable 默认 true
 * public record AgentSwitched(...) implements SessionEvent { }
 *
 * &#64;SessionEventType(value = SessionEventTypes.TEXT_DELTA, durable = false)  // live 事件
 * public record TextDelta(...) implements SessionEvent { }
 * </pre>
 *
 * @param value type 字符串，引用 {@link SessionEventTypes} 常量（编译期常量，满足注解属性要求）
 * @param durable 是否持久化到事件流，默认 true（28/32 为 durable，仅 4 个 live delta 为 false）
 * @param stream 事件归属的事件流维度，默认 {@link EventStream#MAIN}（音频事件标 AUDIO，EventBus 据此路由到独立音频存储）
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SessionEventType {

	String value();

	boolean durable() default true;

	EventStream stream() default EventStream.MAIN;

}
