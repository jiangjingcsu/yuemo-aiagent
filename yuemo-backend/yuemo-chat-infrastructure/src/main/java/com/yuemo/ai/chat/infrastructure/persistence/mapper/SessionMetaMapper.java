package com.yuemo.ai.chat.infrastructure.persistence.mapper;

import tools.jackson.databind.ObjectMapper;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.CompactionCursor;
import com.yuemo.ai.chat.domain.model.session.ParentInfo;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.SessionStatus;
import com.yuemo.ai.chat.domain.model.session.RevertState;
import com.yuemo.ai.chat.domain.model.session.usage.UsageSnapshot;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.shared.Timestamps;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Session 元信息序列化/反序列化映射器。
 * <p>
 * 负责将 Session 聚合根的元信息序列化为 .meta.json 文件内容，以及从 .meta.json 反序列化重构 Session。
 * </p>
 * <p>
 * meta.json 格式：
 * </p>
 * <pre>
 * {
 *   "id": "ses_xxx",
 *   "title": "会话标题",
 *   "status": "active",
 *   "workspaceId": "00000000-0000-0000-0000-000000000000",
 *   "subpath": null,
 *   "agent": "coder",
 *   "model": {"provider": "anthropic", "model": "claude-sonnet-4"},
 *   "permissionMode": "default",
 *   "usage": {
 *     "sessionId": "ses_xxx",
 *     "sessionTotals": {"input": 5000, "output": 2000, "reasoning": 100, "cacheRead": 200, "cacheWrite": 100, "cost": {...}},
 *     "turns": {
 *       "turn_xxx": {
 *         "turnId": "turn_xxx",
 *         "turnTotals": {...},
 *         "finishedAt": "2026-07-19T10:00:00Z",
 *         "steps": {
 *           "msg_yyy": {"stepId": "msg_yyy", "ownUsage": {...}}
 *         }
 *       }
 *     }
 *   },
 *   "timestamps": {"createdAt": "...", "updatedAt": "..."},
 *   "revert": null,
 *   "parentInfo": null
 * }
 * </pre>
 * <p>
 * 重构说明：原 {@code projectId} + {@code location.directory} 双字段已合并为单一 {@code workspaceId} 字段，
 * 对齐 DDD "聚合根间只引用标识"原则——Session 只持有 WorkspaceId 引用，cwd 由应用层从 Workspace 派生。
 * </p>
 * <p>
 * 重构后 cost/tokens 字段已移除——token 与费用账本独立为 {@link UsageSnapshot}，持久化到 meta.json 的
 * {@code usage} 节点。子 session 独立计费，自带自己的 usage 节点，不再上卷到父 session。
 * </p>
 */
@Component
public class SessionMetaMapper {

	private final ObjectMapper objectMapper;

	public SessionMetaMapper(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	/**
	 * 序列化 Session 元信息为 JSON 字符串（不含 usage 快照）。
	 * <p>
	 * 用于子 session 或不涉及 usage 变更的场景（如 switchModel）。主 session turn 结束时应使用
	 * {@link #toMetaJson(Session, UsageSnapshot)} 持久化最新 usage 快照。
	 * </p>
	 * @param session 会话聚合根
	 * @return JSON 字符串
	 */
	public String toMetaJson(Session session) {
		return toMetaJson(session, null);
	}

	/**
	 * 序列化 Session 元信息 + usage 快照为 JSON 字符串。
	 * @param session 会话聚合根
	 * @param usage SessionUsage 快照，null 表示不写入 usage 节点
	 * @return JSON 字符串
	 */
	public String toMetaJson(Session session, UsageSnapshot usage) {
		try {
			MetaData meta = MetaData.from(session, usage);
			return objectMapper.writeValueAsString(meta);
		}
		catch (Exception e) {
			throw new IllegalStateException("序列化会话元信息失败: " + session.id(), e);
		}
	}

	/**
	 * 从 JSON 字符串反序列化重构 Session 聚合根。
	 * @param json JSON 字符串
	 * @return Session 聚合根
	 */
	public Session fromMetaJson(String json) {
		try {
			MetaData meta = objectMapper.readValue(json, MetaData.class);
			return meta.toSession();
		}
		catch (Exception e) {
			throw new IllegalStateException("反序列化会话元信息失败", e);
		}
	}

	/**
	 * 从 meta.json 字符串提取 usage 快照（持久化基线）。
	 * <p>
	 * 用于 SessionUsage 初始化时重建——反序列化 {@code usage} 节点为 {@link UsageSnapshot}， 供
	 * {@code SessionUsage.reconstitute(snapshot)} 重建内存账本。
	 * </p>
	 * @param json meta.json 字符串
	 * @return usage 快照，meta.json 中无 usage 节点时返回 null
	 */
	public UsageSnapshot extractUsageSnapshot(String json) {
		try {
			MetaData meta = objectMapper.readValue(json, MetaData.class);
			return meta.usage();
		}
		catch (Exception e) {
			throw new IllegalStateException("提取 usage 快照失败", e);
		}
	}

	/**
	 * meta.json 的数据传输对象。 使用 record 保证不可变，字段名与 JSON 属性一一对应。
	 * <p>
	 * 重构后使用单一 {@code workspaceId} 字段取代 {@code projectId} + {@code location.directory}， 对齐
	 * DDD "聚合根间只引用标识"原则。
	 * </p>
	 */
	private record MetaData(String id, String title, String status, String workspaceId, String subpath, String agent,
			ModelSelector model, PermissionMode permissionMode, PermissionMode prePlanMode, UsageSnapshot usage,
			Timestamps timestamps, RevertState revert, ParentInfo parentInfo, CompactionCursor lastCompactionCursor,
			Boolean ttsEnabled, ToolMode toolMode, List<String> dynamicToolNames) {

		/** 从 Session 聚合根 + usage 快照提取元信息 */
		static MetaData from(Session s, UsageSnapshot usage) {
			return new MetaData(s.id().value(), s.title(), s.status().code(), s.workspaceId().toString(), s.subpath(),
					s.agent(), s.model(), s.permissionMode(), s.prePlanMode(), usage, s.timestamps(), s.revert(),
					s.parentInfo(), s.lastCompactionCursor(), s.ttsEnabled(), s.toolMode(), s.dynamicToolNames());
		}

		/** 重构为 Session 聚合根 */
		Session toSession() {
			return Session.reconstitute(SessionId.of(id), title, SessionStatus.fromCode(status),
					WorkspaceId.of(workspaceId), subpath, agent, model, permissionMode, prePlanMode, timestamps, revert,
					parentInfo, lastCompactionCursor, ttsEnabled, toolMode, dynamicToolNames);
		}
	}

}
