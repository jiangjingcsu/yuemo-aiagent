package com.yuemo.ai.chat.domain.model.capability.tool;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;

/**
 * 工具决策策略接口（多态，分离决策逻辑与聚合根状态）。
 * <p>
 * 每个工具类型对应一个 ToolPolicy 实现，封装该工具的领域决策规则（参数校验、路径安全、类型分流等）。 {@link Tool} 聚合根只持状态， 决策委托给本策略。
 * </p>
 *
 * <p>
 * <b>泛型设计</b>：{@code ToolPolicy<T, D>} 将策略与特定输入/决策类型绑定：
 * </p>
 * <ul>
 * <li>{@code T extends ToolInput}：强类型输入，供 {@link #inputType()} 暴露 Class 给适配器做 Jackson
 * 反序列化</li>
 * <li>{@code D extends Decision}：声明本策略产出的 Decision 子类型，用于与 {@code ToolExecutor<D>} 配对注册。
 * {@link #decide} 返回基类 {@link Decision}（可能是 {@link Reject} 或 {@code D}），适配器强转为 {@code D}
 * 传给执行器</li>
 * </ul>
 *
 * <p>
 * <b>domain 零 Jackson 依赖</b>：本接口在 domain 层，不依赖 Jackson。 输入反序列化由 infrastructure 适配器负责，
 * 反序列化后传入强类型 {@link ToolCallRequest}，保持 domain 层纯净。
 * </p>
 *
 * @param <T> 工具输入参数类型
 * @param <D> 工具决策类型（用于与 ToolExecutor 配对）
 */
public interface ToolPolicy<T extends ToolInput, D extends Decision> {

	/**
	 * 工具输入参数的 Class 类型（供适配器做 Jackson 反序列化）。
	 * <p>
	 * 默认通过反射解析实现类上 {@code ToolPolicy<T, D>} 声明的第一个泛型实参，子类无需再手写
	 * {@code return XxxInput.class;} 样板。若解析失败（如存在中间抽象类），子类可手写覆盖本方法。
	 * </p>
	 * <p>
	 * ponytail: 仅处理"实现类直接 implements ToolPolicy<T, D>"的情形。若未来引入中间抽象层 （如
	 * {@code AbstractFooPolicy<T,D> implements ToolPolicy<T,D>}），需扩展为沿继承链递归查找。
	 * 当前所有工具策略均直接实现本接口，足够使用。 反射每次工具调用执行一次，如成为瓶颈可加 {@code Class<?> -> Class<?>} 静态缓存。
	 * </p>
	 * @return 输入参数类型
	 */
	@SuppressWarnings("unchecked")
	default Class<T> inputType() {
		for (Type t : getClass().getGenericInterfaces()) {
			if (t instanceof ParameterizedType pt && pt.getRawType() == ToolPolicy.class) {
				Type arg = pt.getActualTypeArguments()[0];
				if (arg instanceof Class<?> c) {
					return (Class<T>) c;
				}
			}
		}
		throw new IllegalStateException("无法解析 ToolPolicy 泛型实参: " + getClass() + "（若存在中间抽象类，请手写 inputType() 覆盖本默认方法）");
	}

	/**
	 * 领域决策（纯逻辑，无 IO）。
	 * <p>
	 * 执行参数校验、路径安全检查、类型分流等纯领域逻辑，返回 {@link Decision}：
	 * </p>
	 * <ul>
	 * <li>{@link Reject}：校验失败，携带拒绝原因</li>
	 * <li>工具特定 Decision（{@code D}）：校验通过，携带执行器所需的结构化参数</li>
	 * </ul>
	 * @param tool 工具聚合根（提供 spec/config 等状态）
	 * @param req 强类型工具调用请求
	 * @return 决策结果（Reject 或工具特定 Decision）
	 */
	Decision decide(Tool tool, ToolCallRequest<T> req);

	/**
	 * 从强类型输入提取权限规则匹配用的字符串（如 file_path、command）。
	 * <p>
	 * 供 {@code PermissionService} 做 pattern 匹配。默认返回 null（不参与 pattern 匹配，仅按工具名 permission
	 * 匹配）。
	 * </p>
	 * @param input 工具输入参数
	 * @return 匹配输入字符串，null 表示不参与 pattern 匹配
	 */
	default String extractPermissionInput(T input) {
		return null;
	}

	/**
	 * 从强类型输入提取工具要访问的文件系统路径（供 ParallelToolCallingManager 做路径越权预检查）。
	 * <p>
	 * 与 {@link #extractPermissionInput(ToolInput)} 的差异：
	 * </p>
	 * <ul>
	 * <li>{@code extractPermissionInput} 返回的字符串供 PermissionRule 的 pattern 匹配（如
	 * {@code *.env}）， 对 Grep/Glob 返回 pattern 而非路径</li>
	 * <li>{@code extractToolPath} 返回的路径供 {@code workspace.resolveWithinMainDir(path)}
	 * 预检查越权， 必须是真实的文件系统路径（file_path / search root path）</li>
	 * </ul>
	 * <p>
	 * 默认返回 null（如 Bash 工具不通过 resolveWithinMainDir 校验，走 workdir 通道），各文件类工具覆盖本方法。
	 * </p>
	 * @param input 工具输入参数
	 * @return 工具要访问的文件系统路径字符串（相对或绝对），null 表示不参与路径预检查
	 */
	default String extractToolPath(T input) {
		return null;
	}

	/**
	 * 校验 workspace 注入（多个 Policy 共用的前置校验，自检场景可能未注入）。
	 * @param req 工具调用请求
	 * @return null 表示通过；非 null 表示应直接返回的 Reject
	 */
	default Reject requireWorkspace(ToolCallRequest<T> req) {
		return req.workspace() == null ? new Reject("错误: 缺少工作区上下文（workspace 未注入 ToolContext）") : null;
	}

}
