package com.yuemo.ai.chat.domain.port.repository;

import java.util.function.Function;

import com.yuemo.ai.chat.domain.model.configuration.AppContext;

/**
 * 应用运行时上下文仓储端口。
 * <p>
 * 由 infrastructure 层实现，负责 {@link AppContext} 的持久化。 AppContext 是单例值对象（全用户级，非聚合根），
 * 仅提供整体加载与保存，无按 ID 查找。
 * </p>
 */
public interface ContextRepository {

	/** 加载应用上下文，文件不存在时返回 {@link AppContext#empty()} */
	AppContext load();

	/** 保存应用上下文（整体覆盖） */
	void save(AppContext context);

	/**
	 * 原子地读取-修改-写入应用上下文。
	 * <p>
	 * 实现需保证 load -> updater -> save 整体在锁内执行，避免并发 read-modify-write 丢失更新。 若 updater
	 * 返回与输入相同的引用（未变更），实现可跳过持久化。
	 * </p>
	 * @param updater 接收当前上下文，返回更新后的上下文
	 * @return 更新后的上下文
	 */
	AppContext update(Function<AppContext, AppContext> updater);

}
