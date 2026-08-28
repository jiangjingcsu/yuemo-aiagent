package com.yuemo.ai.chat.domain.port.gateway;

/**
 * 工具运行时可达性探测端口（每 turn 一次的分析事实源）。
 * <p>
 * 由 infrastructure 层实现（{@code ToolReachabilityAnalyser}），供 application 层上下文组装器在装配工具集时
 * 剔除不可用工具（bash 不可达去 Bash；记忆未启用或 embedding 可达不可达去记忆工具），以及环境段提示词拼装复用同一探测结果。
 * </p>
 * <p>
 * <b>探测时机</b>：每个 turn 装配 ChatContext 前调用 {@link #analyze()} 实时探测一次并缓存于实现内部 （turn
 * 结束即弃）。不再像旧 {@code BashAvailabilityPort} 那样启动期探测并缓存整个 JVM 生命周期——否则用户安装 bash 或
 * 重新配置记忆后必须重启服务才生效（体验差）。本端口保证装好/改好配置后下一个 turn 自动识别，无需重启。
 * </p>
 * <p>
 * {@link #current()} 返回最近一次 {@link #analyze()} 的结果，供同一 turn 内的环境段等消费方读取，避免重复探测 （同一实现内
 * analyze 与 current 共享一次探测结果，工具过滤与环境段同源）。
 * </p>
 * <p>
 * <b>与 {@link #isAllowedTool()}（白名单）的关系</b>：本端口是更外层的「运行时能力事实」，判定与白名单无关——
 * 工具即便在白名单内，若运行时不可达也要剔除；白名单是注册表的子集（业务允许），本端口是注册表的运行时能力子集。
 * </p>
 */
public interface ToolReachabilityPort {

	/**
	 * 实时探测 bash 与记忆的运行时可达性，并作为当前 turn 的快照缓存供 {@link #current()} 读取。
	 * <p>
	 * 记忆仅在 {@code memory.enabled()} 为 true 时探测 embedding 可达性；未启用则
	 * {@code memoryReachable=false} （记忆工具不召入，无需分析）。探测失败不抛错，降级为对应不可达（true=false），绝不阻断 turn
	 * 启动。
	 * </p>
	 * @return 当前 turn 的工具可达性快照
	 */
	ToolReachability analyze();

	/**
	 * 最近一次 {@link #analyze()} 的快照（同一 turn 内供环境段等消费）。
	 * <p>
	 * 若从未 {@link #analyze()} 过，返回一个「全部不可达」的保守快照（不会导致越权放行）。
	 * </p>
	 * @return 快照（保守兜底：全部不可达）
	 */
	ToolReachability current();

	/**
	 * 工具可达性快照（不可变值对象）。
	 *
	 * @param bashReachable bash 是否可达（不可达时剔除 Bash 工具）
	 * @param memoryReachable 记忆是否可用（未启用或 embedding 不可达时为 false，剔除记忆工具）
	 * @param bashDescription bash 可达性人类可读描述（写入环境段 "- Bash:" 行）
	 */
	record ToolReachability(boolean bashReachable, boolean memoryReachable, String bashDescription) {

		/** 保守兜底：从未探测时全部视为不可达（不越权放行任何工具） */
		public static ToolReachability unknown() {
			return new ToolReachability(false, false, "不可用（尚未探测）");
		}
	}

}