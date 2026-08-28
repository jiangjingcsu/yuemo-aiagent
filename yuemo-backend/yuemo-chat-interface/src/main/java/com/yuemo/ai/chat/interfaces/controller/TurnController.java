package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.result.TurnListResult;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.dto.TurnListResponse;
import com.yuemo.ai.chat.interfaces.dto.TurnMutationResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;

/**
 * Turn 控制器（REST）。
 * <p>
 * 按 turn 聚合查询对话流，替代旧 {@code MessageController}（按消息分页）。 前端按 turn 渲染对话：一个 turn = 一次用户输入 +
 * 一次 AI 回复（含 turn 内多 step 工具调用 + 自动压缩），消息数量不固定，按 turnId 组织。
 * </p>
 * <p>
 * turn=message 模型：UserMessage/AssistantMessage/CompactionMessage 均通过 turnId 字段
 * 标识归属（自动压缩归当前 turn，手动压缩作为独立 turn）。turnId 独立生成，与 messageId 解耦。
 * </p>
 * <p>
 * 端点列表：
 * </p>
 * <ul>
 * <li>GET /api/session/{id}/turn — 按 turn 分页查询对话流</li>
 * <li>DELETE /api/session/{id}/turn/{turnId} — 删除指定 turn（仅删对话记录，不回滚文件）</li>
 * <li>POST /api/session/{id}/turn/{turnId}/rollback — 回退到指定 turn 之前（删该 turn 及之后所有 turn +
 * 回滚文件）</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/session/{id}/turn")
@Validated
public class TurnController {

	private final SessionApplicationService applicationService;

	public TurnController(SessionApplicationService applicationService) {
		this.applicationService = applicationService;
	}

	/**
	 * 按 turn 查询对话流（游标分页）。
	 * @param id 会话 ID
	 * @param workspaceId 工作区 ID
	 * @param before 游标 turnId（不含），可为 null
	 * @param limit 分页大小，默认 20，范围 [1, 50]
	 * @return turn 分页结果
	 */
	@GetMapping
	public TurnListResponse list(@PathVariable String id, @RequestParam String workspaceId,
			@RequestParam(required = false) String before,
			@RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
		TurnId cursor = before != null ? TurnId.of(before) : null;
		TurnListResult result = applicationService.listTurns(SessionId.of(id), WorkspaceId.of(workspaceId), cursor,
				limit);
		return TurnListResponse.from(result);
	}

	/**
	 * 删除指定 turn（用户消息 + 助手消息 + 工具调用等）。
	 * <p>
	 * 仅删除对话记录，不回滚文件修改。删除后剩余行的 version 重新连续编号，前端需重新拉 listTurns + 重新订阅 SSE。
	 * </p>
	 * @param id 会话 ID
	 * @param turnId turn ID
	 * @param workspaceId 工作区 ID
	 * @return 变更结果（含删除行数与变更后剩余 turn 数；{@code remainingTurns == 0} 表示会话已清空）
	 */
	@DeleteMapping("/{turnId}")
	public TurnMutationResponse deleteTurn(@PathVariable String id, @PathVariable String turnId,
			@RequestParam String workspaceId) {
		return TurnMutationResponse
			.from(applicationService.deleteTurn(SessionId.of(id), TurnId.of(turnId), WorkspaceId.of(workspaceId)));
	}

	/**
	 * 回退到指定 turn 之前（时间倒流 + 文件回滚）。
	 * <p>
	 * 删除该 turn 及之后的所有 turn 事件行 + 按 turnId 回滚这些 turn 修改的文件。前端需重新拉 listTurns + 重新订阅 SSE。
	 * </p>
	 * @param id 会话 ID
	 * @param turnId turn ID
	 * @param workspaceId 工作区 ID
	 * @return 变更结果（含删除行数与变更后剩余 turn 数；{@code remainingTurns == 0} 表示会话已清空）
	 */
	@PostMapping("/{turnId}/rollback")
	public TurnMutationResponse rollbackToTurn(@PathVariable String id, @PathVariable String turnId,
			@RequestParam String workspaceId) {
		return TurnMutationResponse
			.from(applicationService.rollbackToTurn(SessionId.of(id), TurnId.of(turnId), WorkspaceId.of(workspaceId)));
	}

}
