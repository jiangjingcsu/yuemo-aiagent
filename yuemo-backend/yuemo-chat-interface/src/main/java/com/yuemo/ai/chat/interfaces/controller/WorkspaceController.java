package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.command.CreateWorkspaceCommand;
import com.yuemo.ai.chat.application.result.WorkspaceResult;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.dto.CreateWorkspaceRequest;
import com.yuemo.ai.chat.interfaces.dto.WorkspaceResponse;
import com.yuemo.ai.chat.interfaces.dto.WorkspaceSummaryResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 工作区管理控制器（REST）。
 * <p>
 * 提供工作区的创建、查询、删除接口。 工作区是独立的项目容器，用户必须先创建工作区，再在工作区内创建会话。
 * </p>
 * <p>
 * 资源不存在语义由 application 层抛 {@link com.yuemo.ai.chat.domain.exception.BusinessException}
 * （携带 {@link com.yuemo.ai.chat.domain.enums.AppError#WORKSPACE_NOT_FOUND}）， 由
 * {@link com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler} 统一翻译为 HTTP 404，
 * Controller 内不再自行 try-catch 翻译，避免分层泄漏与重复代码。
 * </p>
 */
@RestController
@RequestMapping("/api/workspaces")
public class WorkspaceController {

	private final WorkspaceApplicationService applicationService;

	public WorkspaceController(WorkspaceApplicationService applicationService) {
		this.applicationService = applicationService;
	}

	/** 创建工作区 */
	@PostMapping
	public ResponseEntity<WorkspaceResponse> create(@Valid @RequestBody CreateWorkspaceRequest request) {
		CreateWorkspaceCommand command = request.toCommand();
		WorkspaceResult result = applicationService.createWorkspace(command);
		return ResponseEntity.status(HttpStatus.CREATED).body(WorkspaceResponse.from(result));
	}

	/** 查询所有工作区 */
	@GetMapping
	public List<WorkspaceResponse> list() {
		return applicationService.listWorkspaces().stream().map(WorkspaceResponse::from).toList();
	}

	/**
	 * 查询所有工作区摘要（含 session 计数），供前端启动时一次性加载。
	 * <p>
	 * 与 {@link #list()} 的区别：本端点额外聚合 session 数量，避免前端初始化阶段为每个 workspace 单独调用 listSessions
	 * 端点。路由位置在 {@code /{id}} 之前，确保 Spring MVC 优先匹配字面路径 "summary" 而非路径变量。
	 * </p>
	 */
	@GetMapping("/summary")
	public List<WorkspaceSummaryResponse> summary() {
		return applicationService.listWorkspaceSummary().stream().map(WorkspaceSummaryResponse::from).toList();
	}

	/** 删除工作区（不存在由 application 层抛 BusinessException(WORKSPACE_NOT_FOUND) → 全局处理器返 404） */
	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@PathVariable String id) {
		WorkspaceId workspaceId = WorkspaceId.of(id);
		applicationService.deleteWorkspace(workspaceId);
	}

	/**
	 * 切换工作区：更新当前激活工作区 ID 并预热新工作区 cwd 下的 skills/agents/rules 项目级缓存。
	 * <p>
	 * 与 PATCH /api/preferences 更新 currentWorkspaceId 的区别：本端点额外触发项目级缓存预热，
	 * 确保切换后首次会话无需等待懒加载。
	 * </p>
	 */
	@PostMapping("/{id}/switch")
	public WorkspaceResponse activate(@PathVariable String id) {
		WorkspaceId workspaceId = WorkspaceId.of(id);
		return WorkspaceResponse.from(applicationService.switchWorkspace(workspaceId));
	}

}
