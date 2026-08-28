package com.yuemo.ai.chat.application.workflow;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowProgressEvent;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunSnapshot;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunStatus;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowAgentProgress;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowEnded;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowPhaseChanged;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowStarted;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowProgressEmitter;

/**
 * 工作流进度事件发布器（application 层，对齐 Claude Code 的 ProgressStore reducer）。
 * <p>
 * 引擎 emit {@link WorkflowProgressEvent} → 本组件把事件归约为运行快照 {@link WorkflowRunSnapshot}
 * （供编排层查询），并<b>桥接为 SessionEvent 经 {@link EventPublisher} 推送 SSE</b>
 * （live-only，前端实时展示工作流进度）。
 * </p>
 * <p>
 * <b>runId → sessionId 映射</b>：编排层 launch 时经 {@link #register} 注册； 未注册的
 * run（无会话上下文）只维护快照、不推 SSE。
 * </p>
 * <p>
 * <b>线程安全</b>：agent 完成事件可能来自多个线程，快照用 {@link ConcurrentHashMap} 按 runId 隔离， 事件发布为线程安全的
 * {@code publish} 单入口。
 * </p>
 */
@Component
public class WorkflowProgressPublisher implements WorkflowProgressEmitter {

	/** 运行快照（按 runId）。 */
	private final Map<String, WorkflowRunSnapshot> byId = new ConcurrentHashMap<>();

	/** runId → 会话 ID（launch 时注册，SSE 推送目标）。 */
	private final Map<String, SessionId> sessionByRunId = new ConcurrentHashMap<>();

	/** 订阅者（编排层/前端查询变更通知）。 */
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

	private final AtomicLong updatedSeq = new AtomicLong();

	private final EventPublisher eventPublisher;

	public WorkflowProgressPublisher(EventPublisher eventPublisher) {
		this.eventPublisher = eventPublisher;
	}

	/** 注册 runId → 会话 ID（编排层 launch 时调用）。 */
	public void register(String runId, SessionId sessionId) {
		if (runId != null && sessionId != null) {
			sessionByRunId.put(runId, sessionId);
		}
	}

	@Override
	public void emit(WorkflowProgressEvent event) {
		byId.compute(event.runId(), (runId, snap) -> apply(snap, event));
		publishEvent(event);
		for (Runnable listener : listeners) {
			listener.run();
		}
	}

	/** 订阅快照变更；返回取消订阅函数。 */
	public Runnable subscribe(Runnable listener) {
		listeners.add(listener);
		return () -> listeners.remove(listener);
	}

	/** 快照变更版本号（供前端增量同步）。 */
	public long version() {
		return updatedSeq.get();
	}

	/** 列出全部运行快照（按更新时间倒序）。 */
	public List<WorkflowRunSnapshot> list() {
		return byId.values().stream().sorted((a, b) -> Long.compare(b.updatedAt(), a.updatedAt())).toList();
	}

	/** 查询单个运行快照。 */
	public WorkflowRunSnapshot get(String runId) {
		return byId.get(runId);
	}

	// ------------------------------------------------------------------------
	// SSE 桥接：引擎事件 → SessionEvent（live-only）
	// ------------------------------------------------------------------------

	private void publishEvent(WorkflowProgressEvent event) {
		SessionId sessionId = sessionByRunId.get(event.runId());
		if (sessionId == null) {
			return;
		}
		Instant now = Instant.now();
		switch (event) {
			case WorkflowProgressEvent.RunStarted e ->
				eventPublisher.publish(new WorkflowStarted(sessionId, e.runId(), e.workflowName(), now), sessionId);
			case WorkflowProgressEvent.PhaseStarted e -> eventPublisher
				.publish(new WorkflowPhaseChanged(sessionId, e.runId(), e.phase(), false, now), sessionId);
			case WorkflowProgressEvent.PhaseDone e ->
				eventPublisher.publish(new WorkflowPhaseChanged(sessionId, e.runId(), e.phase(), true, now), sessionId);
			case WorkflowProgressEvent.AgentStarted e -> eventPublisher.publish(new WorkflowAgentProgress(sessionId,
					e.runId(), e.agentId(), e.label(), e.phase(), "running", null, 0, 0, now), sessionId);
			case WorkflowProgressEvent.AgentDone e ->
				eventPublisher.publish(new WorkflowAgentProgress(sessionId, e.runId(), e.agentId(), e.label(),
						e.phase(), "done", resultKind(e.result()), 0, 0, now), sessionId);
			case WorkflowProgressEvent.AgentProgress e ->
				eventPublisher.publish(new WorkflowAgentProgress(sessionId, e.runId(), e.agentId(), e.label(),
						e.phase(), "running", null, e.tokenCount(), e.toolCount(), now), sessionId);
			case WorkflowProgressEvent.Log e -> {
				// log 仅调试，不推 SSE
			}
			case WorkflowProgressEvent.RunDone e -> eventPublisher.publish(
					new WorkflowEnded(sessionId, e.runId(), statusStr(e.status()), e.returnValue(), e.error(), now),
					sessionId);
		}
	}

	private static String resultKind(AgentRunResult result) {
		return switch (result) {
			case AgentRunResult.Ok ok -> "ok";
			case AgentRunResult.Skipped skipped -> "skipped";
			case AgentRunResult.Dead dead -> "dead";
		};
	}

	private static String statusStr(WorkflowRunStatus status) {
		return switch (status) {
			case COMPLETED -> "completed";
			case FAILED -> "failed";
			case KILLED -> "killed";
			case RUNNING -> "running";
		};
	}

	// ------------------------------------------------------------------------
	// 事件归约（快照）
	// ------------------------------------------------------------------------

	private WorkflowRunSnapshot apply(WorkflowRunSnapshot snap, WorkflowProgressEvent event) {
		updatedSeq.incrementAndGet();
		if (snap == null) {
			snap = new WorkflowRunSnapshot(event.runId(), "workflow", WorkflowRunStatus.RUNNING, List.of(), null,
					List.of(), null, null, System.currentTimeMillis(), System.currentTimeMillis());
		}
		return switch (event) {
			case WorkflowProgressEvent.RunStarted e -> snap.withWorkflowName(e.workflowName());
			case WorkflowProgressEvent.PhaseStarted e -> snap.addPhase(e.phase());
			case WorkflowProgressEvent.PhaseDone e -> snap.withCurrentPhase(
					snap.currentPhase() != null && snap.currentPhase().equals(e.phase()) ? null : snap.currentPhase());
			case WorkflowProgressEvent.AgentStarted e -> snap.upsertAgent(agentSnap(e.agentId(), e.label(), e.phase()));
			case WorkflowProgressEvent.AgentDone e ->
				snap.upsertAgent(finishAgentSnap(e.agentId(), e.label(), e.phase(), e.result()));
			case WorkflowProgressEvent.AgentProgress e ->
				snap.upsertAgent(snap.agent(e.agentId()).withTokenCount(e.tokenCount()).withToolCount(e.toolCount()));
			case WorkflowProgressEvent.Log e -> snap;
			case WorkflowProgressEvent.RunDone e ->
				snap.withStatus(e.status()).withReturnValue(e.returnValue()).withError(e.error());
		};
	}

	private static WorkflowRunSnapshot.AgentSnapshot agentSnap(int id, String label, String phase) {
		return new WorkflowRunSnapshot.AgentSnapshot(id, label, phase, "running", null, null, 0, 0);
	}

	private static WorkflowRunSnapshot.AgentSnapshot finishAgentSnap(int id, String label, String phase,
			AgentRunResult result) {
		String outputShape = result instanceof AgentRunResult.Ok ok && ok.output() instanceof java.util.Map ? "object"
				: "text";
		return new WorkflowRunSnapshot.AgentSnapshot(id, label, phase, "done", resultKind(result), outputShape, 0, 0);
	}

}