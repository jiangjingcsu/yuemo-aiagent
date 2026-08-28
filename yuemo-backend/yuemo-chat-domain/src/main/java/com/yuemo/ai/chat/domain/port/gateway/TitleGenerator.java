package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * 会话标题生成端口。
 * <p>
 * 根据首条用户消息异步生成会话标题并更新 session。 由 application 层实现，走 HiddenAgentExecutor 调用 title hidden
 * agent（无工具 / 无 step / 无 advisor 的单次 LLM 调用）。
 * </p>
 *
 * @author yuemo
 */
public interface TitleGenerator {

	/**
	 * 异步生成会话标题并更新 session。
	 * <p>
	 * 内部异步执行（不阻塞调用方），调 HiddenAgentExecutor 拿 title 后调 session.updateTitle 产出
	 * SessionTitleUpdated 事件，经 EventBus 发布（落盘 + SSE 推送）。
	 * </p>
	 * <p>
	 * <b>必须直接操作传入的 session 实例</b>：当前 turn 的 session 随容器装载，turn 结束由
	 * {@code persistUsageSnapshot} 用同一实例持久化。若内部再 {@code loadMeta} 出新实例更新标题，turn 结束持久化 会用
	 * title 仍为 null 的实例覆盖文件，导致标题丢失。直接改传入实例即可保证无论异步与 turn 结束谁先落盘， 最终文件都带标题。
	 * </p>
	 * @param session 当前 turn 的会话聚合根（直接操作该实例，与 turn 结束持久化共用同一对象）
	 * @param firstUserMessage 首条用户消息文本（用于生成标题）
	 * @param workspace 工作区聚合根（用于持久化）
	 */
	void generate(Session session, String firstUserMessage, Workspace workspace);

}
