package com.yuemo.ai.chat.domain.model.chatcontext;

/**
 * 运行时元数据容器 —— ChatContext 5 个内部组件之一。
 * <p>
 * <b>职责</b>：持有 {@link RequestRuntime}，agent/model 切换时更新。
 * </p>
 * <p>
 * <b>角色定位</b>：
 * </p>
 * <ul>
 * <li>不参与事件流（运行时元数据不是事件）</li>
 * <li>仅由 Assembler 在 session 创建时初始化 + 切换 agent/model 时更新</li>
 * <li>提供给 ChatStreamOrchestrator / Tool 调用层读取 workspace/cwd/model/agent</li>
 * </ul>
 * <p>
 * <b>线程安全</b>：volatile 保证可见性，单写多读场景下无需 synchronized。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Assembler
 *     participant RH as RuntimeHolder
 *
 *     Assembler->>RH: initialize(initial)
 *     Note over RH: runtime = initial
 *
 *     Assembler->>RH: reload(newRuntime)
 *     Note over RH: runtime 替换为 newRuntime
 *
 *     Assembler->>RH: runtime()
 *     RH-->>Assembler: RequestRuntime
 * ```
 * @formatter:on
 */
public final class RuntimeHolder {

	/** 请求级运行时元数据（reload 时可更新，如切换 agent/model） */
	private volatile RequestRuntime runtime;

	/**
	 * session 创建时一次性初始化。
	 * @param initial 初始运行时元数据，不能为 null
	 */
	public void initialize(RequestRuntime initial) {
		if (initial == null) {
			throw new IllegalArgumentException("运行时元数据不能为空");
		}
		this.runtime = initial;
	}

	/**
	 * agent/model 切换时重新加载。
	 * @param newRuntime 新运行时元数据，不能为 null
	 */
	public void reload(RequestRuntime newRuntime) {
		if (newRuntime == null) {
			throw new IllegalArgumentException("运行时元数据不能为空");
		}
		this.runtime = newRuntime;
	}

	/**
	 * 返回当前运行时元数据。
	 * @return 运行时元数据（可能为 null，仅 initialize 之前）
	 */
	public RequestRuntime runtime() {
		return runtime;
	}

}
