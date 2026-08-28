package com.yuemo.ai.chat.domain.port.permission;

import java.util.List;
import java.util.concurrent.TimeoutException;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.model.session.event.PermissionAsked;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * 权限询问端口（用例端口 / driving port）。
 *
 * <p>
 * ASK 权限规则的阻塞-回复机制。infra 的工具执行器（如 PlanEnterTool、ExitPlanModeTool）及
 * {@code ParallelToolCallingManager} 编排的 Ask 权限决策通过本端口发起询问； 应用编排层
 * （{@code YuemoPermissionAskCoordinator}）实现本端口，发布
 * {@link com.yuemo.ai.chat.domain.model.event.PermissionAsked} 事件并通过 SSE 推送给前端， 阻塞当前工具执行线程
 * 等待用户决策。
 * </p>
 *
 * <p>
 * 端口定义在 domain，由 infrastructure 层（{@code YuemoPermissionAskCoordinator}）实现，infra 的工具调用，避免反向依赖。
 * </p>
 *
 * <p>
 * 与 {@link com.yuemo.ai.chat.domain.port.question.UserQuestionAskPort} 的区别：
 * </p>
 * <ul>
 * <li>权限询问返回 {@link PermissionEffect}（allow/deny），用户问题询问返回
 * Map&lt;String, String&gt;（question → label）</li>
 * <li>权限询问有 remember 标志（用户可选择"始终允许/始终拒绝"），用户问题询问无此概念</li>
 * <li>权限询问携带 toolCallId + toolName + inputJson（前端展示工具调用上下文）， 用户问题询问携带 questionsJson（前端展示问题对话框）</li>
 * </ul>
 *
 * <p>
 * 阻塞-回复时序图：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Tool as Tool
 *     participant PAC as YuemoPermissionAskCoordinator
 *     participant EP as EventPublisher
 *     participant FE as 前端
 *     Tool->>PAC: ask(sessionId, childSessionId, workspace, ...)
 *     PAC->>PAC: 生成 askId + 创建 future
 *     PAC->>EP: publish(PermissionAsked, sessionId)
 *     EP->>FE: SSE push session.next.permission.asked
 *     FE->>FE: 展示权限确认对话框
 *     FE->>PAC: POST /api/session/{id}/permission/{askId}/resolve
 *     PAC->>PAC: future.complete(decision)
 *     PAC-->>Tool: 返回 PermissionEffect
 * ```
 * @formatter:on
 */
public interface PermissionAskPort {

	/**
	 * 发起权限询问并阻塞等待用户决策。
	 * <p>
	 * 方法会阻塞当前线程直到用户回复或超时。阻塞期间 SSE 流正常推送。
	 * </p>
	 * <p>
	 * 分流：{@code childSessionId=null} 表示 main agent 场景，事件推送目标=当前 session；
	 * {@code childSessionId!=null} 表示 subagent 场景，事件推送目标=父 session（参数 sessionId）。 两种场景均走
	 * {@link com.yuemo.ai.chat.domain.port.event.EventPublisher#publish} 单入口，
	 * PermissionAsked 是 live-only 事件（durable=false），publish 自动不落盘。
	 * </p>
	 * @param sessionId 事件推送目标 session id（main agent=当前 session；subagent=父 session）
	 * @param childSessionId 子 session id（main agent 传 null；subagent 传子 session id）
	 * @param workspace 工作区聚合根（workspace.id() 写入 LocationRef 元信息；live 事件不落盘）
	 * @param turnId 所属 turn 的唯一标识（写入 PermissionAsked 事件，供前端归属到 turn）
	 * @param stepId 所属 step 的标识（写入 PermissionAsked 事件，供前端归属到 step）
	 * @param callId 工具调用 id（前端展示用，便于关联工具调用上下文）
	 * @param toolName 工具名称（如 "Bash"、"PlanEnter"）
	 * @param inputJson 工具输入参数 JSON（前端展示工具将执行的具体操作）
	 * @return 用户决策（ALLOW 或 DENY）
	 * @throws TimeoutException 等待用户回复超时
	 * @throws InterruptedException 线程被中断（如会话中断）
	 */
	PermissionEffect ask(SessionId sessionId, SessionId childSessionId, Workspace workspace, TurnId turnId,
			StepId stepId, ToolCallId callId, String toolName, String inputJson)
			throws TimeoutException, InterruptedException;

	/**
	 * 回复权限询问。
	 * @param askId 询问 id
	 * @param decision 用户决策（ALLOW 或 DENY）
	 * @param remember 是否记住决策（true=用户选择"始终允许/始终拒绝"，未来可加入权限规则缓存）
	 * @return true=回复成功，false=askId 不存在或已超时
	 */
	boolean resolve(AskId askId, PermissionEffect decision, boolean remember);

	/**
	 * 列出指定会话当前所有待回复的权限询问（按创建时间升序）。
	 * <p>
	 * 用于前端 SSE 重连或会话切换后恢复 UI 状态：live 事件 {@link PermissionAsked} 不持久化
	 * （durable=false），用户刷新页面或切换会话后只能通过此接口拉取当前 pending 询问重建对话框。 对齐 opencode 的
	 * {@code forSession} 查询模式（SSE 实时通知 + HTTP 状态拉取双通道）。
	 * </p>
	 * @param sessionId 会话 id
	 * @return pending 询问列表（按 timestamp 升序），无则返回空列表
	 */
	List<PermissionAsked> listPending(SessionId sessionId);

}
