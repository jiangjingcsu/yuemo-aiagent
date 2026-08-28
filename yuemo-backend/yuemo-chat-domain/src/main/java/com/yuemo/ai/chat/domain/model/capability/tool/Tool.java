package com.yuemo.ai.chat.domain.model.capability.tool;

import com.yuemo.ai.chat.domain.enums.ToolType;

/**
 * 工具聚合根（统一身份、类型、规格、决策行为）。
 * <p>
 * 一个 Tool 类承载所有工具的共性状态，差异通过两个多态点消化：
 * </p>
 * <ul>
 * <li>{@link ToolSpec}：工具规格的数据结构（描述 + 输入 Schema，由仓储加载）</li>
 * <li>{@link ToolPolicy}：工具决策规则（由 {@link ToolType#policyFactory()} 构造时注入，无状态策略）</li>
 * </ul>
 *
 * <p>
 * <b>身份标识</b>：{@link ToolType} 枚举既是聚合根的身份标识，又是路由键。 替代旧的 {@code ToolId} 值对象，消除冗余身份层。
 * {@link #type()} 返回的枚举值唯一确定一个工具，{@link #toolName()} 便捷方法返回 {@code type().toolName()} 供日志使用。
 * </p>
 *
 * <p>
 * <b>聚合根持有决策行为</b>：聚合根构造时通过 {@code type.policyFactory().get()} 注入 {@link ToolPolicy}，
 * 并暴露 {@link #decide(ToolCallRequest)}、{@link #inputType()}、{@link #extractPermissionInput(ToolInput)}
 * 三个委托方法。调用方无需感知 {@link ToolPolicy} 的存在，聚合根成为唯一对外入口——Policy 作为内部策略对象被封装，
 * 不对外暴露 accessor。治愈贫血聚合根，消除 {@code decide(Tool, req)} 的 Tool 参数噪声。
 * </p>
 *
 * <p>
 * <b>工厂方法</b>：{@link #create} 校验不变量（type/spec 非空），并通过 {@link ToolType#policyFactory()}
 * 注入 Policy，保证聚合根始终合法且自包含决策能力。
 * </p>
 *
 * <p>
 * <b>不可变状态</b>：{@code type/spec/policy} 均不可变（身份、规格、策略固定，变更需重建聚合根）。
 * 运行时配置不进聚合根，由 infrastructure 执行器实时从 {@code ToolConfigPort} 读取，支持 PATCH 热更新。
 * </p>
 *
 * <p>
 * 构建：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["create(type, spec)"] --> B{"type/spec 非空?"}
 *     B -- 否 --> C["抛 IllegalArgumentException"]
 *     B -- 是 --> D["type.policyFactory().get() 注入 Policy"]
 *     D --> E["私有构造，返回聚合根"]
 * ```
 * @formatter:on
 */
public final class Tool {

	private final ToolType type;

	private final ToolSpec spec;

	private final ToolPolicy<?, ?> policy;

	private Tool(ToolType type, ToolSpec spec, ToolPolicy<?, ?> policy) {
		this.type = type;
		this.spec = spec;
		this.policy = policy;
	}

	/**
	 * 领域工厂方法：构建合法的 Tool 聚合根（自动注入 Policy）。
	 * <p>
	 * 校验不变量：type/spec 非空。Policy 通过 {@link ToolType#policyFactory()} 延迟创建注入， 规避枚举初始化循环（详见
	 * {@link ToolType#policyFactory()}）。
	 * </p>
	 * @param type 工具类型（身份标识 + 路由键 + 工具名来源 + Policy 工厂宿主）
	 * @param spec 工具规格（描述 + 输入 Schema）
	 * @return 合法的 Tool 实例（已注入 Policy，具备决策能力）
	 * @throws IllegalArgumentException type 或 spec 为 null
	 */
	public static Tool create(ToolType type, ToolSpec spec) {
		if (type == null) {
			throw new IllegalArgumentException("ToolType 不能为空");
		}
		if (spec == null) {
			throw new IllegalArgumentException("ToolSpec 不能为空");
		}
		ToolPolicy<?, ?> policy = type.policyFactory().get();
		return new Tool(type, spec, policy);
	}

	/**
	 * 工具类型（聚合根身份标识 + 路由键 + 工具名来源 + Policy 工厂宿主）。
	 * @return 工具类型
	 */
	public ToolType type() {
		return type;
	}

	/**
	 * 工具规格（描述 + 输入 Schema）。
	 * @return 工具规格
	 */
	public ToolSpec spec() {
		return spec;
	}

	/**
	 * 工具名（便捷方法，等同 {@code type().toolName()}）。
	 * <p>
	 * 供注册中心、日志、事件上报按工具名标识。 DDD 架构内路由优先用 {@link #type()} 枚举， 本方法仅用于需要字符串的场景（如日志、JSON 序列化）。
	 * </p>
	 * @return 工具名
	 */
	public String toolName() {
		return type.toolName();
	}

	/**
	 * 工具输入参数的 Class 类型（聚合根行为，委托给内聚的 {@link ToolPolicy}）。
	 * <p>
	 * 供适配器层做 Jackson 反序列化（{@code objectMapper.readValue(json, tool.inputType())}）。 domain
	 * 只声明类型元数据， 不使用反射——反射消费由 infrastructure 适配器负责，保持 domain 层纯净。
	 * </p>
	 * <p>
	 * 本方法让外部无需感知 {@link ToolPolicy} 的存在，聚合根成为唯一对外入口。
	 * </p>
	 * @return 输入参数类型
	 */
	// policy 字段为 ToolPolicy<?, ?>，调用具体泛型方法时需强转 raw type；类型安全由 ToolType.policyFactory() 的
	// Policy/ToolCallRequest 泛型配对保证
	@SuppressWarnings({ "rawtypes", "unchecked" })
	public Class<? extends ToolInput> inputType() {
		return ((ToolPolicy) policy).inputType();
	}

	/**
	 * 从强类型输入提取权限规则匹配用的字符串（聚合根行为，委托给内聚的 {@link ToolPolicy}）。
	 * <p>
	 * 供适配器层在权限决策前调用，提取字符串供 {@code PermissionRule.matchesPattern} 匹配（如
	 * {@code *.env}、{@code /secret/*}）。
	 * </p>
	 * @param input 工具输入参数
	 * @return 匹配输入字符串（如文件路径/命令），null 表示不参与 pattern 匹配
	 */
	// policy 字段为 ToolPolicy<?, ?>，调用具体泛型方法时需强转 raw type；类型安全由 ToolType.policyFactory() 的
	// Policy/ToolCallRequest 泛型配对保证
	@SuppressWarnings({ "rawtypes", "unchecked" })
	public String extractPermissionInput(ToolInput input) {
		return ((ToolPolicy) policy).extractPermissionInput(input);
	}

	/**
	 * 从强类型输入提取工具要访问的文件系统路径（聚合根行为，委托给内聚的 {@link ToolPolicy}）。
	 * <p>
	 * 供 {@code ParallelToolCallingManager} 在路径越权预检查阶段调用，提取路径供
	 * {@code workspace.resolveWithinMainDir(path)} 试解析。
	 * </p>
	 * @param input 工具输入参数
	 * @return 工具要访问的文件系统路径字符串（file_path / search root path），null 表示该工具不参与路径预检查
	 */
	// policy 字段为 ToolPolicy<?, ?>，调用具体泛型方法时需强转 raw type；类型安全由 ToolType.policyFactory() 的
	// Policy/ToolCallRequest 泛型配对保证
	@SuppressWarnings({ "rawtypes", "unchecked" })
	public String extractToolPath(ToolInput input) {
		return ((ToolPolicy) policy).extractToolPath(input);
	}

	/**
	 * 领域决策（聚合根行为，委托给注入的 {@link ToolPolicy}）。
	 * <p>
	 * 执行参数校验、路径安全检查、类型分流等纯领域逻辑，返回 {@link Decision}：
	 * </p>
	 * <ul>
	 * <li>{@link Reject}：校验失败，携带拒绝原因</li>
	 * <li>工具特定 Decision：校验通过，携带执行器所需的结构化参数</li>
	 * </ul>
	 * <p>
	 * 本方法是聚合根对外的决策入口，调用方无需感知 {@link ToolPolicy} 的存在。 内部通过 raw type 强转调用
	 * {@code policy.decide(this, req)}，类型安全由 {@link ToolType#policyFactory()} 的
	 * Policy/ToolCallRequest 泛型配对保证。
	 * </p>
	 * @param req 强类型工具调用请求
	 * @return 决策结果（Reject 或工具特定 Decision）
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	public Decision decide(ToolCallRequest<?> req) {
		return ((ToolPolicy) policy).decide(this, req);
	}

}
