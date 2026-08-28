package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowExecutionRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowProgressEvent;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunStatus;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowScriptExecutorPort;

/**
 * GraalJS 工作流脚本执行引擎（对齐 Claude Code 的 {@code new AsyncFunction} 模型）。
 * <p>
 * <b>脚本模型</b>：脚本 = 注入 6 个 hook + args + budget 的 {@code async function} 函数体 （从
 * {@code WorkflowScriptParser} 剥离 meta 后得到）。脚本内可写 {@code await agent(...)} /
 * {@code await parallel([...])} / {@code await pipeline(items, ...stages)} 以及
 * {@code phase()} / {@code log()} / {@code workflow()}，顶层 {@code return} 即运行返回值。
 * </p>
 * <p>
 * <b>执行模型</b>（v1）：hook 以<b>同步阻塞</b>风格暴露给 JS——agent() 在调用线程 阻塞等待子代理完成并返回结果；parallel() 在 JS
 * 侧按 Promise.all 语义串行/并行执行 thunks （thunks 调用 agent() 时同步返回 Promise.resolve 包装，实际由引擎驱动推进）。
 * GraalJS Context 单线程独占（一个 run 一个 Context），不跨线程共享，天然规避多线程 访问 Context 的不安全边界。
 * </p>
 * <p>
 * <b>确定性沙箱</b>：Date.now()/new Date()（无参）/Math.random() 抛错——保证同名脚本 每次回放产出一致（resume 的前提）；禁用
 * host 类访问与 IO（安全边界）。
 * </p>
 * <p>
 * <b>journal 回放</b>：resume 时按调用顺序比对 key（sha256(prompt+规范化opts)），命中直接
 * 返回缓存结果（不重跑、不占预算），失配则从分歧点 live 执行并截断。
 * </p>
 */
@Component
public class GraalWorkflowScriptExecutor implements WorkflowScriptExecutorPort {

	private static final Logger log = LoggerFactory.getLogger(GraalWorkflowScriptExecutor.class);

	/** 脚本默认并发（对齐 Claude Code DEFAULT_MAX_CONCURRENCY）。 */
	public static final int DEFAULT_MAX_CONCURRENCY = 3;

	/** 并发绝对上限。 */
	public static final int MAX_CONCURRENCY_CAP = 16;

	/** 脚本执行超时（防止脚本死循环/未决 Promise 卡住线程）。 */
	private static final long SCRIPT_TIMEOUT_MILLIS = 30 * 60 * 1000L;

	/** 微任务 drain 轮询间隔（毫秒）。 */
	private static final long DRAIN_POLL_INTERVAL_MILLIS = 1;

	/** 全局结果槽（JS 侧赋值的运行结果）。 */
	private static final String RESULT_SLOT = "__workflow_result__";

	@Override
	public WorkflowRunResult execute(WorkflowExecutionRequest req) {
		emit(req, new WorkflowProgressEvent.RunStarted(req.runId(), req.workflowName(), null));

		// 运行状态（journal 装载在 run 内完成）；budgetTotal 为 null 表示不限制
		WorkflowRunState state = new WorkflowRunState(computeConcurrency(req), req.budgetTotal());
		// 装载 journal（resume 且指定了 journalPort）
		if (req.resume() && req.journalPort() != null) {
			state.journal(req.journalPort().read(req.runId()));
		}
		WorkflowHookSupport hooks = new WorkflowHookSupport(req, state, (nameOrRef, args) -> {
			throw new WorkflowException("workflow() 子工作流待 Phase 3 接入（命名解析在 application 层）");
		});

		try (Context context = buildContext(req)) {
			// 注入 hooks 代理 + 脚本全局参数
			context.getBindings("js").putMember("__workflow_hooks__", makeHooksProxy(context, hooks));
			context.getBindings("js")
				.putMember("__workflow_args__",
						req.args() != null ? context.asValue(req.args()) : context.asValue(null));
			Value result = awaitScriptResult(context, req.scriptBody());
			// 取消优先：WorkflowAbortedException 从 Java 抛到 JS 后被 wrapper 捕获为 error，
			// 若此时已请求取消则判定 KILLED（而非 FAILED），保持取消语义
			if (req.isCancelled() && isErrorResult(result)) {
				log.info("[WORKFLOW] 运行被取消 (runId={})", req.runId());
				emit(req, new WorkflowProgressEvent.RunDone(req.runId(), WorkflowRunStatus.KILLED, null, null));
				return WorkflowRunResult.killed();
			}
			return finish(req, result);
		}
		catch (WorkflowAbortedException e) {
			log.warn("[WORKFLOW] 运行被取消 (runId={})", req.runId());
			emit(req, new WorkflowProgressEvent.RunDone(req.runId(), WorkflowRunStatus.KILLED, null, null));
			return WorkflowRunResult.killed();
		}
		catch (PolyglotException e) {
			String msg = sanitize(e.getMessage());
			log.warn("[WORKFLOW] 脚本执行失败 (runId={}): {}", req.runId(), msg);
			emit(req, new WorkflowProgressEvent.RunDone(req.runId(), WorkflowRunStatus.FAILED, null, msg));
			return WorkflowRunResult.failed(msg);
		}
		catch (Exception e) {
			String msg = sanitize(e.getMessage());
			log.warn("[WORKFLOW] 脚本执行异常 (runId={}): {}", req.runId(), msg);
			emit(req, new WorkflowProgressEvent.RunDone(req.runId(), WorkflowRunStatus.FAILED, null, msg));
			return WorkflowRunResult.failed(msg);
		}
	}

	/**
	 * 构建 GraalJS Context：禁 host 类访问与 IO（脚本只允许调用注入 hook）。
	 */
	private static Context buildContext(WorkflowExecutionRequest req) {
		return Context.newBuilder("js")
			.allowHostAccess(HostAccess.ALL)
			.allowHostClassLookup(c -> false)
			.allowIO(false)
			.build();
	}

	/**
	 * 构造 hooks 代理对象（JS 侧以 __workflow_hooks__.xxx 调用）。 所有 hook 同步阻塞执行（调度线程独占
	 * Context，无并发进入）。
	 */
	private static Value makeHooksProxy(Context context, WorkflowHookSupport hooks) {
		return context.asValue(new ProxyObject() {
			@Override
			public Object getMember(String key) {
				return switch (key) {
					case "agent" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> {
						String prompt = args.length > 0 && args[0].isString() ? args[0].asString() : "";
						Map<String, Object> opts = args.length > 1 ? toJavaMap(args[1]) : Map.of();
						return hooks.agent(prompt, opts);
					};
					case "parallel" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> {
						List<Object> results = new ArrayList<>();
						if (args.length > 0 && args[0].hasArrayElements()) {
							for (long i = 0; i < args[0].getArraySize(); i++) {
								Value thunk = args[0].getArrayElement(i);
								// v1 执行模型：thunk 为 JS 函数，须在引擎线程（当前 Context 线程）同步执行；
								// 若 thunk 内部调用 agent()（同步阻塞）则串行推进。并行语义见 Phase 3 事件循环。
								Value out = thunk.execute();
								results.add(toJava(out));
							}
						}
						return results;
					};
					case "pipeline" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> {
						List<Object> items = new ArrayList<>();
						if (args.length > 0 && args[0].hasArrayElements()) {
							for (long i = 0; i < args[0].getArraySize(); i++) {
								items.add(toJava(args[0].getArrayElement(i)));
							}
						}
						// stage 函数（从第 1 个参数起）；v1 同步执行（串行），并行见 Phase 3
						List<Object> results = new ArrayList<>();
						for (int i = 0; i < items.size(); i++) {
							Object prev = items.get(i);
							for (int s = 1; s < args.length; s++) {
								final Value stageFn = args[s];
								prev = toJava(stageFn.execute(context.asValue(prev), context.asValue(items.get(i)), i));
							}
							results.add(prev);
						}
						return results;
					};
					case "phase" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> {
						hooks.phase(args.length > 0 && args[0].isString() ? args[0].asString() : "");
						return null;
					};
					case "log" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> {
						hooks.log(args.length > 0 && args[0].isString() ? args[0].asString() : "");
						return null;
					};
					case "workflow" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> {
						Object ref = args.length > 0 ? toJava(args[0]) : null;
						Object a = args.length > 1 ? toJava(args[1]) : null;
						return hooks.workflow(ref, a);
					};
					case "total" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> hooks.total();
					case "spent" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> hooks.spent();
					case "remaining" -> (org.graalvm.polyglot.proxy.ProxyExecutable) args -> hooks.remaining();
					default -> null;
				};
			}

			@Override
			public Object getMemberKeys() {
				return java.util.List.of("agent", "parallel", "pipeline", "phase", "log", "workflow", "total", "spent",
						"remaining");
			}

			@Override
			public boolean hasMember(String key) {
				return java.util.Set
					.of("agent", "parallel", "pipeline", "phase", "log", "workflow", "total", "spent", "remaining")
					.contains(key);
			}

			@Override
			public void putMember(String key, Value value) {
				// 只读代理
			}
		});
	}

	/**
	 * 组装并执行脚本 wrapper，轮询等待运行结果（微任务 drain 兜底）。
	 * @return {@link #RESULT_SLOT} 全局槽（{kind: ok/error, value/error}）
	 */
	private static Value awaitScriptResult(Context context, String body) {
		String wrapper = buildWrapper(body);
		context.eval("js", wrapper);
		long deadline = System.currentTimeMillis() + SCRIPT_TIMEOUT_MILLIS;
		Value bindings = context.getBindings("js");
		while (System.currentTimeMillis() < deadline) {
			if (bindings.hasMember(RESULT_SLOT)) {
				return bindings.getMember(RESULT_SLOT);
			}
			// 强制进入引擎 drain 微任务（让 `await Promise.resolve(...)` 的续体得以执行）
			context.eval("js", "void 0");
			try {
				Thread.sleep(DRAIN_POLL_INTERVAL_MILLIS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new WorkflowException("脚本执行被中断");
			}
		}
		throw new WorkflowException("脚本执行超时（未在 " + SCRIPT_TIMEOUT_MILLIS / 1000 + "s 内完成）");
	}

	/**
	 * 构造执行 wrapper：注入 hook 参数、Date/Math 沙箱、内部并行实现，并把最终结果写入全局槽。
	 * <p>
	 * 脚本函数体内层以 {@code async} 执行，支持顶层 {@code return} 返回值。 parallel/pipeline 以 Promise.all
	 * 语义实现（v1 实际串行推进，见类注释）。
	 * </p>
	 */
	private static String buildWrapper(String body) {
		return """
				(() => {
				  // ===== 确定性沙箱：Date/Math =====
				  const __origDate = Date;
				  const __origMath = Math;
				  function __sandboxedDate(...args) {
				    if (args.length === 0) {
				      throw new Error('NonDeterministicError: new Date()/Date.now() 在 workflow 脚本中不可用（会破坏 resume 确定性），请通过 args 传入时间戳');
				    }
				    return new __origDate(...args);
				  }
				  __sandboxedDate.now = () => { throw new Error('NonDeterministicError: Date.now() 在 workflow 脚本中不可用'); };
				  __sandboxedDate.parse = __origDate.parse;
				  __sandboxedDate.UTC = __origDate.UTC;
				  Date = __sandboxedDate;
				  Math.random = () => { throw new Error('NonDeterministicError: Math.random() 在 workflow 脚本中不可用'); };

				  // ===== hook 注入 =====
				  const agent = (prompt, opts) => __workflow_hooks__.agent(prompt, opts);
				  const parallel = (thunks) => __workflow_hooks__.parallel(thunks);
				  const pipeline = (items, ...stages) => __workflow_hooks__.pipeline(items, ...stages);
				  const phase = (title) => __workflow_hooks__.phase(title);
				  const log = (message) => __workflow_hooks__.log(message);
				  const workflow = (nameOrRef, args) => __workflow_hooks__.workflow(nameOrRef, args);
				  const budget = {
				    total: () => __workflow_hooks__.total(),
				    spent: () => __workflow_hooks__.spent(),
				    remaining: () => __workflow_hooks__.remaining(),
				  };
				  const args = globalThis.__workflow_args__;

				  globalThis.__workflow_result__ = undefined;
				  Promise.resolve().then(async () => {
				    try {
				      const r = await (async () => {
				    """
				+ body
				+ """
						      })();
						      globalThis.__workflow_result__ = { kind: 'ok', value: r };
						    } catch (e) {
						      globalThis.__workflow_result__ = { kind: 'error', error: String(e && e.stack ? e.stack : e) };
						    }
						  });
						})();
						""";
	}

	/**
	 * 读取运行结果：ok → 返回 Java 兼容值；error → 抛 {@link WorkflowException}。
	 */
	private static WorkflowRunResult finish(WorkflowExecutionRequest req, Value result) {
		String kind = result.getMember("kind") != null ? result.getMember("kind").asString() : "ok";
		if ("error".equals(kind)) {
			String error = result.getMember("error").asString();
			emit(req, new WorkflowProgressEvent.RunDone(req.runId(), WorkflowRunStatus.FAILED, null, error));
			return WorkflowRunResult.failed(error);
		}
		// bug: value member 可能为 undefined/null
		Object value = result.getMember("value") != null ? toJava(result.getMember("value")) : null;
		emit(req, new WorkflowProgressEvent.RunDone(req.runId(), WorkflowRunStatus.COMPLETED, value, null));
		return WorkflowRunResult.completed(value);
	}

	/** 结果槽是否为 error（供取消优先判定）。 */
	private static boolean isErrorResult(Value result) {
		Value kind = result.getMember("kind");
		return kind != null && "error".equals(kind.asString());
	}

	// ------------------------------------------------------------------------
	// 值转换与工具
	// ------------------------------------------------------------------------

	private static Map<String, Object> toJavaMap(Value v) {
		Map<String, Object> map = new HashMap<>();
		if (v == null || v.isNull() || !v.hasMembers()) {
			return map;
		}
		for (String key : v.getMemberKeys()) {
			map.put(key, toJava(v.getMember(key)));
		}
		return map;
	}

	private static Object toJava(Value v) {
		if (v == null || v.isNull()) {
			return null;
		}
		if (v.isString()) {
			return v.asString();
		}
		if (v.isBoolean()) {
			return v.asBoolean();
		}
		if (v.isNumber()) {
			double d = v.asDouble();
			// 整数值归一化为整型（避免 JS 的 double 与 Java 整型不等价）
			if (d == Math.floor(d) && !Double.isInfinite(d)) {
				long l = (long) d;
				return (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? (int) l : l;
			}
			return d;
		}
		if (v.hasArrayElements()) {
			List<Object> list = new ArrayList<>();
			for (long i = 0; i < v.getArraySize(); i++) {
				list.add(toJava(v.getArrayElement(i)));
			}
			return list;
		}
		if (v.hasMembers()) {
			return toJavaMap(v);
		}
		return v.toString();
	}

	private static int computeConcurrency(WorkflowExecutionRequest req) {
		Integer max = req.maxConcurrency();
		if (max == null || max <= 0) {
			return DEFAULT_MAX_CONCURRENCY;
		}
		return Math.min(MAX_CONCURRENCY_CAP, max);
	}

	private static String sanitize(String msg) {
		return msg == null || msg.isBlank() ? "未知脚本错误" : msg;
	}

	private static void emit(WorkflowExecutionRequest req, WorkflowProgressEvent event) {
		if (req.progressEmitter() != null) {
			req.progressEmitter().emit(event);
		}
	}

}