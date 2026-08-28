package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowExecutionRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowJournalKey;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowProgressEvent;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowAgentPort;

/**
 * 工作流 hooks 支持（agent / parallel / pipeline / phase / log / workflow）——纯 Java 实现， 不含
 * GraalJS 依赖；GraalJS 引擎把 JS 侧 hook 调用桥接到这里。
 * <p>
 * <b>线程安全</b>：{@code parallel()} 的多个 {@code agent()} 可能并行执行（虚拟线程池）。 journal
 * 检查/回放/追加与预算计数存在共享状态竞争，用 {@link ReentrantLock} 保护 （项目硬规定：虚拟线程池上禁止 synchronized）。
 * </p>
 */
public final class WorkflowHookSupport {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(WorkflowHookSupport.class);

	private static final int DEFAULT_MAX_TOTAL_AGENTS = 1000;

	private final WorkflowExecutionRequest req;

	private final WorkflowRunState state;

	private final WorkflowAgentPort agentPort;

	private final int maxTotalAgents;

	/** 共享状态锁：journal 检查/回放/追加、agent 计数、预算累加。 */
	private final ReentrantLock lock = new ReentrantLock();

	/** 子 workflow 执行器（runWorkflow 注入）。 */
	private final SubWorkflowRunner subWorkflowRunner;

	public WorkflowHookSupport(WorkflowExecutionRequest req, WorkflowRunState state,
			SubWorkflowRunner subWorkflowRunner) {
		this.req = req;
		this.state = state;
		this.agentPort = req.agentPort();
		this.maxTotalAgents = req.maxTotalAgents() != null ? req.maxTotalAgents() : DEFAULT_MAX_TOTAL_AGENTS;
		this.subWorkflowRunner = subWorkflowRunner;
	}

	/**
	 * agent() hook：journal 命中 → 直接返回缓存结果；否则信号量 + 预算检查后调子代理。 并行安全：journal
	 * 检查/回放与预算累加在锁内，子代理执行（长 IO）在锁外。
	 * @param prompt 子代理指令
	 * @param opts 调用参数（schema/label/phase/model/maxTokens/agentType）
	 * @return 成功时输出（文本或对象），skipped/dead 时 null
	 */
	public Object agent(String prompt, Map<String, Object> opts) {
		Map<String, Object> optsNorm = opts != null ? opts : Map.of();
		// 剔除仅展示字段后计算确定性 key（journal 回放契约）
		String key = WorkflowJournalKey.commit(prompt, stripDisplayFields(optsNorm));
		String label = asString(optsNorm.get("label"));
		String phase = firstNonNull(asString(optsNorm.get("phase")), null);

		// —— 锁内：journal 回放检查 / agent 计数 ——
		int agentId;
		lock.lock();
		try {
			if (state.agentCount() >= maxTotalAgents) {
				throw new WorkflowException("workflow 超出 agent() 总数上限（" + maxTotalAgents + "）");
			}
			agentId = (int) state.nextAgentId();
			if (state.journalHit(key)) {
				JournalEntry entry = state.consumeJournalEntry();
				emit(new WorkflowProgressEvent.AgentDone(req.runId(), agentId, label, phase, entry.result()));
				return resultToOutput(entry.result());
			}
			// 分歧：丢弃后续 journal，截断持久化（从分歧点 live 执行）
			if (state.journal() != null && state.journalIndex() < state.journal().size()) {
				state.invalidateJournal();
				if (req.journalPort() != null) {
					req.journalPort().truncate(req.runId());
				}
			}
		}
		finally {
			lock.unlock();
		}

		// —— 锁外：信号量 + 预算检查（可取消）——
		try (AutoCloseable slot = state.semaphore().acquire(req.cancellation())) {
			if (req.isCancelled()) {
				throw new WorkflowAbortedException();
			}
			lock.lock();
			try {
				state.budget().assertCanSpend();
				state.incrementAgentCount();
			}
			finally {
				lock.unlock();
			}
			emit(new WorkflowProgressEvent.AgentStarted(req.runId(), agentId, label, phase));

			AgentRunResult result = runWithRetry(params(prompt, optsNorm, phase));

			lock.lock();
			try {
				if (result instanceof AgentRunResult.Ok ok) {
					state.budget().addOutputTokens(ok.outputTokens());
				}
				JournalEntry entry = new JournalEntry(key, agentId, result);
				if (req.journalPort() != null) {
					req.journalPort().append(req.runId(), entry);
				}
			}
			finally {
				lock.unlock();
			}
			emit(new WorkflowProgressEvent.AgentDone(req.runId(), agentId, label, phase, result));
			return resultToOutput(result);
		}
		catch (WorkflowAbortedException | WorkflowException | BudgetExhaustedException e) {
			throw e;
		}
		catch (Exception e) {
			throw new WorkflowException("agent() 执行失败: " + e.getMessage(), e);
		}
	}

	/** phase() hook：切换当前 phase 并发送 started/done 事件（脚本主流程调用，不并发）。 */
	public void phase(String title) {
		if (state.currentPhase() != null) {
			emit(new WorkflowProgressEvent.PhaseDone(req.runId(), state.currentPhase()));
		}
		state.currentPhase(title);
		emit(new WorkflowProgressEvent.PhaseStarted(req.runId(), title));
	}

	/** log() hook：发送 log 事件。 */
	public void log(String message) {
		emit(new WorkflowProgressEvent.Log(req.runId(), message));
	}

	/** budget 预算上限（null = 不限制）。 */
	public Long total() {
		return state.budget().total();
	}

	/** budget 已花费输出 token。 */
	public long spent() {
		return state.budget().spent();
	}

	/** budget 剩余可用（不限时返回 Long.MAX_VALUE）。 */
	public long remaining() {
		return state.budget().remaining();
	}

	/**
	 * workflow() hook：执行子 workflow（复用同一 run 的 journal/并发/预算），仅允许 1 层嵌套。
	 * @param nameOrRef 命名工作流名或 {@code {scriptPath}} 引用
	 * @param args 子工作流入参
	 * @return 子工作流顶层 return 值
	 */
	public Object workflow(Object nameOrRef, Object args) {
		if (state.depth() >= 1) {
			throw new WorkflowException("workflow() 嵌套仅允许一层");
		}
		String ref = nameOrRef instanceof String s ? s
				: (nameOrRef instanceof Map<?, ?> m && m.get("scriptPath") instanceof String sp ? sp : null);
		if (ref == null) {
			throw new WorkflowException("workflow() 需要 name 字符串或 { scriptPath } 对象");
		}
		return subWorkflowRunner.run(ref, args);
	}

	/** 子 workflow 执行器（引擎注入，避免循环依赖）。 */
	public interface SubWorkflowRunner {

		Object run(String nameOrRef, Object args);

	}

	// ------------------------------------------------------------------------
	// 内部工具
	// ------------------------------------------------------------------------

	private AgentRunResult runWithRetry(WorkflowAgentPort.WorkflowAgentCall call) {
		AgentRunResult result = invokeOnce(call);
		// dead / 非取消异常自动重试一次；重试失败降级 dead 不拖垮 workflow
		if (result instanceof AgentRunResult.Dead dead) {
			log.warn("agent 返回 dead（{}），重试一次", dead.reason());
			result = invokeOnce(call);
		}
		return result;
	}

	private AgentRunResult invokeOnce(WorkflowAgentPort.WorkflowAgentCall call) {
		if (req.isCancelled()) {
			throw new WorkflowAbortedException();
		}
		try {
			return agentPort.run(call);
		}
		catch (WorkflowAbortedException e) {
			throw e;
		}
		catch (Exception e) {
			// 后端抛错：重试一次；仍失败降级 dead
			log.warn("agent 后端抛错（{}），重试一次", e.getMessage());
			try {
				return agentPort.run(call);
			}
			catch (Exception e2) {
				return new AgentRunResult.Dead(AgentRunResult.DeadReason.RUN_AGENT_THREW, e2.getMessage());
			}
		}
	}

	private WorkflowAgentPort.WorkflowAgentCall params(String prompt, Map<String, Object> opts, String phase) {
		return new WorkflowAgentPort.WorkflowAgentCall(prompt, opts.get("schema"), asString(opts.get("model")),
				opts.get("maxTokens") instanceof Number n ? n.intValue() : null, asString(opts.get("agentType")));
	}

	/** 剔除仅展示字段（label/phase）—— journal key 稳定性契约。 */
	private static Map<String, Object> stripDisplayFields(Map<String, Object> opts) {
		java.util.LinkedHashMap<String, Object> copy = new java.util.LinkedHashMap<>(opts);
		copy.remove("label");
		copy.remove("phase");
		return copy;
	}

	private static String firstNonNull(String a, String b) {
		return a != null ? a : b;
	}

	private static String asString(Object o) {
		return o instanceof String s ? s : null;
	}

	private static Object resultToOutput(AgentRunResult result) {
		return result instanceof AgentRunResult.Ok ok ? ok.output() : null;
	}

	private void emit(WorkflowProgressEvent event) {
		if (req.progressEmitter() != null) {
			req.progressEmitter().emit(event);
		}
	}

}