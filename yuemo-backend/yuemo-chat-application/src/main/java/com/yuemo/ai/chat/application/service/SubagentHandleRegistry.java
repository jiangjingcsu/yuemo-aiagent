package com.yuemo.ai.chat.application.service;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.gateway.ChatStreamHandle;

/**
 * 子代理句柄注册表 -- 维护父会话与其活跃子代理句柄的映射，供父会话中断时级联终止整棵子代理树。
 * <p>
 * 背景：{@link YuemoSubagentExecutor} 在 tool-exec 虚拟线程上以独立 {@link ChatStreamHandle} 阻塞执行子代理，
 * 父会话 {@code interrupt} 只取消父 handle，无法触达子代理。本注册表把"父会话 → 活跃子代理"登记下来， 中断父会话时递归取消所有后代子代理
 * handle，让子代理的 {@code completion().get()} 异常完成，走现有 failTurn 路径正常终止。
 * </p>
 * <p>
 * 线程安全：子代理在虚拟线程并发 register/unregister，中断在 HTTP 线程调 cancelSubtree，多线程并发读写。 采用
 * {@link ConcurrentHashMap} + {@code newKeySet}（内部即为 ConcurrentHashMap.KeySetView），
 * 无显式锁；虚拟线程下避免 synchronized pin 平台线程，符合项目并发约束。
 * </p>
 * <p>
 * ponytail 天花板：cancelSubtree 递归遍历 parent→child 关系，若子代理树极深（每层嵌套一个 subagent）会线性递归， 但
 * subagentDepth 受 AgentDefinition 限制，深度有限，递归安全。
 * </p>
 *
 * @author yuemo
 */
@Component
public final class SubagentHandleRegistry {

	/** 父会话 ID → 直接子代理会话 ID 集合（用于递归遍历整棵子代理树） */
	private final Map<SessionId, Set<SessionId>> childrenByParent = new ConcurrentHashMap<>();

	/** 子代理会话 ID → 其 LLM 调用句柄（用于实际 cancel） */
	private final Map<SessionId, ChatStreamHandle> handleByChild = new ConcurrentHashMap<>();

	/**
	 * 登记一对父子关系及其子句柄。
	 * @param parent 父会话 ID
	 * @param child 子代理会话 ID
	 * @param handle 子代理的 LLM 调用句柄
	 */
	public void register(SessionId parent, SessionId child, ChatStreamHandle handle) {
		childrenByParent.computeIfAbsent(parent, k -> ConcurrentHashMap.newKeySet()).add(child);
		handleByChild.put(child, handle);
	}

	/**
	 * 注销一对父子关系（子代理执行结束/异常时调用）。
	 * @param parent 父会话 ID
	 * @param child 子代理会话 ID
	 */
	public void unregister(SessionId parent, SessionId child) {
		handleByChild.remove(child);
		Set<SessionId> siblings = childrenByParent.get(parent);
		if (siblings != null) {
			siblings.remove(child);
			if (siblings.isEmpty()) {
				childrenByParent.remove(parent, siblings);
			}
		}
	}

	/**
	 * 取消以 {@code rootParent} 为根的整棵子代理子树（递归覆盖嵌套 subagent）。
	 * <p>
	 * 先递归取消孙级，再取消直接子级；取消前从注册表移除对应条目，避免与子代理 executor 的 finally 注销竞态。已自然结束（handle
	 * 已注销）的子代理跳过取消。
	 * </p>
	 * @param rootParent 根父会话 ID（通常为被中断的会话）
	 * @return 实际取消的子代理句柄数
	 */
	public int cancelSubtree(SessionId rootParent) {
		Set<SessionId> visited = ConcurrentHashMap.newKeySet();
		return cancelRecursive(rootParent, visited);
	}

	private int cancelRecursive(SessionId parent, Set<SessionId> visited) {
		// 防环（理论上 parent→child 无环，防御性保护）
		if (!visited.add(parent)) {
			return 0;
		}
		Set<SessionId> children = childrenByParent.remove(parent);
		if (children == null) {
			return 0;
		}
		int count = 0;
		for (SessionId child : children) {
			count += cancelRecursive(child, visited);
			ChatStreamHandle handle = handleByChild.remove(child);
			if (handle != null) {
				handle.cancel();
				count++;
			}
		}
		return count;
	}

}