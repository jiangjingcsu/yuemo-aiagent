package com.yuemo.ai.chat.domain.port.store;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件流存储端口 —— 会话事件溯源的唯一持久化入口。
 * <p>
 * 事件版本号（version）由 EventStore 在 append 时分配，会话内单调递增，作为事件游标。 不同存储介质实现细节：文件式存储下
 * version=行号，数据库式存储下 version=自增主键。
 * </p>
 * <p>
 * 主 session 与子 session（subagent）统一接口：子 session 是独立的 sessionId，
 * 由调用方维护父子关系（SessionRepository.findByParent 查询）。
 * </p>
 * <p>
 * 路径定位由实现内部解决（如文件式存储实现通过 SessionPathCache 反查 workspaceId/parentSessionId）， port 签名不携带
 * WorkspaceId，保持 domain 层纯净。
 * </p>
 */
public interface EventStore {

	/**
	 * 追加 durable 事件到指定 session 的事件流，返回分配好 version 的 envelopes。
	 * <p>
	 * 调用方需先过滤 live-only 事件（durable=false），本方法只处理 durable 事件。 live-only 事件由 EventBus 构造不带
	 * version 的 envelope 直接 SSE 推送，不进入存储。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param events 待追加的 durable 事件列表（调用方已过滤 live-only）
	 * @return 分配 version 后的 envelope 列表（顺序与输入一致）；输入为空时返回空列表
	 */
	List<EventEnvelope> append(SessionId sessionId, List<SessionEvent> events);

	/**
	 * 加载指定 session 中 version 大于 afterVersion 的事件。
	 * <p>
	 * afterVersion 为 null 或 &lt;=0 表示从头加载。 返回的 envelope 按 version 升序排列，含真实 version 与
	 * isReplay 标记。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param afterVersion 事件版本游标，null 或 &lt;=0 表示从头加载
	 * @return 事件信封列表（按 version 升序）；存储不存在时返回空列表
	 */
	List<EventEnvelope> loadAfter(SessionId sessionId, Long afterVersion);

	/**
	 * 查询指定 session 的当前最大 version。
	 * <p>
	 * 用于恢复内存 version 计数器，确保 append 后 version 继续递增不覆盖历史。 存储不存在或为空时返回 0。
	 * </p>
	 * @param sessionId 会话 ID
	 * @return 当前最大 version；无事件时返回 0
	 */
	long currentVersion(SessionId sessionId);

	/**
	 * 删除指定 session 的全部事件数据。
	 * <p>
	 * 由 application 层编排调用（与 SessionRepository.deleteMetaById 配合）。 仅删除事件流文件，不删除 meta/衍生物（由
	 * SessionRepository.deleteMetaById 负责）。
	 * </p>
	 * @param sessionId 会话 ID
	 */
	void deleteBySession(SessionId sessionId);

	/**
	 * 删除指定 turn 的所有事件（"删除该轮对话"场景）。
	 * <p>
	 * 物理删除该 turnId 对应的所有 durable 事件行： 含 turnId 字段的事件直接匹配；只有 stepId 的事件通过 StepStarted 构建的
	 * stepId→turnId 映射归属；PromptAdmitted 通过 Prompted 构建的 messageId→turnId 映射归属。 剩余行的
	 * version 从 1 重新连续编号（version 重排），避免 loadAfter 的行号跳过语义错乱。
	 * </p>
	 * <p>
	 * 不删除子 session 的事件（子 session 是独立 sessionId，由调用方按需 cascade）。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param turnId turn ID
	 * @return 实际删除的事件行数；事件文件不存在时返回 0
	 * @throws IllegalStateException 读写事件文件失败
	 */
	int deleteByTurn(SessionId sessionId, TurnId turnId);

	/**
	 * 截断到指定 turn 之前（"回退到本轮对话前"场景）。
	 * <p>
	 * 删除该 turnId 及其之后的所有事件行：找到第一个属于该 turnId 的事件行号 N，保留前 N-1 行。 version 已是 1 到 N-1
	 * 连续编号，无需重排。
	 * </p>
	 * <p>
	 * 不删除子 session 的事件（子 session 是独立 sessionId，由调用方按需 cascade）。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param turnId turn ID
	 * @return 实际删除的事件行数；事件文件不存在或该 turnId 不存在时返回 0
	 * @throws IllegalStateException 读写事件文件失败
	 */
	int truncateAtTurn(SessionId sessionId, TurnId turnId);

	// ============ 音频事件流（独立 AudioEventStream） ============
	// 音频事件与主对话事件流解耦：独立音频事件文件、独立 version、独立回放。
	// 复用 per-session 写锁，与主事件流写操作互斥，避免同一 session 并发读写交错。

	/**
	 * 追加 durable 音频事件到指定 session 的独立音频事件文件，返回分配好 version 的 envelopes。
	 * <p>
	 * 音频事件 version 在音频事件文件内独立递增（与主事件文件 version 无关联）。 调用方需先过滤 live-only 音频事件
	 * （AudioDelta，durable=false），本方法只处理 durable 音频事件。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param audioEvents 待追加的 durable 音频事件列表（调用方已过滤 live-only）
	 * @return 分配 version 后的 envelope 列表（顺序与输入一致）；输入为空时返回空列表
	 */
	List<EventEnvelope> appendAudio(SessionId sessionId, List<SessionEvent> audioEvents);

	/**
	 * 加载指定 session 音频事件文件中 version 大于 afterVersion 的音频事件。
	 * <p>
	 * afterVersion 为 null 或 &lt;=0 表示从头加载。 返回的 envelope 按 version 升序排列。
	 * </p>
	 * @param sessionId 会话 ID
	 * @param afterVersion 音频事件版本游标，null 或 &lt;=0 表示从头加载
	 * @return 音频事件信封列表（按 version 升序）；音频事件文件不存在时返回空列表
	 */
	List<EventEnvelope> loadAudioAfter(SessionId sessionId, Long afterVersion);

	/**
	 * 查询指定 session 音频事件文件的当前最大 version。
	 * @param sessionId 会话 ID
	 * @return 当前最大 version；音频事件文件不存在或为空时返回 0
	 */
	long audioCurrentVersion(SessionId sessionId);

	/**
	 * 删除指定 session 的音频事件文件。
	 * <p>
	 * 由 application 层编排调用（与 {@link #deleteBySession} 配合，删除 session 时联动清理音频事件文件）。
	 * </p>
	 * @param sessionId 会话 ID
	 */
	void deleteAudioBySession(SessionId sessionId);

}
