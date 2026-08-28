package com.yuemo.ai.chat.domain.model.session.identity;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Identifier 前缀注册表（包级私有）。
 * <p>
 * 持有所有 {@link Identifier} 子类已注册的前缀集合，提供注册时全局唯一性校验。 包级私有——外部无需感知，前缀校验是 Identifier 体系的内部约定。
 * </p>
 * <p>
 * 注册时机：子类类加载时（static 字段初始化），由 JVM 保证每个子类仅注册一次。 重复前缀在第二次注册时直接抛
 * {@link IllegalStateException}，启动即暴露冲突，对齐项目 AppError/ToolResultCode 的 static 块唯一性校验约定。
 * </p>
 * <p>
 * ponytail: 解决"前缀集中配置导致混用"与"各自配置无校验点"的两难——前缀字面量仍由子类自身声明（归属各自类型）， 本注册表仅做注册与去重，不持有前缀定义。
 * </p>
 */
final class IdPrefixRegistry {

	/** 已注册前缀集合，线程安全（子类类加载可能并发触发） */
	private static final Set<String> REGISTERED = ConcurrentHashMap.newKeySet();

	private IdPrefixRegistry() {
	}

	/**
	 * 注册 IdDefinition 并对其前缀做全局唯一性校验。
	 * @param def 子类声明的身份定义（前缀 + 类型名）
	 * @return 传入的 def，便于子类一行完成声明 + 注册
	 * @throws IllegalStateException 前缀已被其他子类注册
	 */
	static IdDefinition register(IdDefinition def) {
		if (!REGISTERED.add(def.prefix())) {
			throw new IllegalStateException("ID 前缀冲突：'" + def.prefix() + "' 已被其他 Identifier 子类注册");
		}
		return def;
	}

	/** 查询所有已注册前缀（只读视图，便于调试/排查） */
	static Set<String> registeredPrefixes() {
		return Collections.unmodifiableSet(REGISTERED);
	}

}
