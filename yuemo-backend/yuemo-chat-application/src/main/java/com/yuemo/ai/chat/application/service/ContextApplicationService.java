package com.yuemo.ai.chat.application.service;

import com.yuemo.ai.chat.application.command.UpdateContextCommand;
import com.yuemo.ai.chat.application.result.AppContextResult;
import com.yuemo.ai.chat.domain.model.configuration.AppContext;
import com.yuemo.ai.chat.domain.port.repository.ContextRepository;

import org.springframework.stereotype.Component;

/**
 * 应用上下文应用服务。
 * <p>
 * 职责：编排应用运行时上下文（context.json）的读取与部分更新用例，协调领域值对象与仓储端口。 作为后端 SSOT 的对外入口，前端启动时调用
 * {@link #getContext()} 加载当前上下文（恢复上次工作现场），变更时调用 {@link #updateContext(UpdateContextCommand)} 部分更新。
 * </p>
 * <p>
 * 原 {@code PreferencesApplicationService}，因领域模型改名（UserPreferences→AppContext） 与文件改名
 * （preferences.json→context.json）而同步重命名，字段精简为运行时上下文三项 （theme/trustedWorkspaces 迁入 ChatSettings）。
 * </p>
 * <p>
 * 部分更新流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["getContext()"] --> B["repository.load()（读内存缓存）"]
 *     B --> C["toResult()"]
 *     D["updateContext(cmd)"] --> E["repository.update()（原子 read-modify-write）"]
 *     E --> F["toResult() 返回更新后"]
 * ```
 * @formatter:on
 */
@Component
public final class ContextApplicationService {

	private final ContextRepository repository;

	public ContextApplicationService(ContextRepository repository) {
		this.repository = repository;
	}

	/** 获取应用上下文 */
	public AppContextResult getContext() {
		return toResult(repository.load());
	}

	/**
	 * 部分更新应用上下文（原子操作）。
	 * <p>
	 * command 中为 null 的字段保持原值不变，非 null 字段（含空串）覆盖原值。
	 * </p>
	 */
	public AppContextResult updateContext(UpdateContextCommand command) {
		AppContext updated = repository
			.update(ctx -> ctx.merge(command.lastCwd(), command.currentWorkspaceId(), command.currentSessionId()));
		return toResult(updated);
	}

	private AppContextResult toResult(AppContext ctx) {
		return new AppContextResult(ctx.lastCwd(), ctx.currentWorkspaceId(), ctx.currentSessionId());
	}

}
