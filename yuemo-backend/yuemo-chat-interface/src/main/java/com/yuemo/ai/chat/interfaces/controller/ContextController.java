package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.command.UpdateContextCommand;
import com.yuemo.ai.chat.application.result.AppContextResult;
import com.yuemo.ai.chat.application.service.ContextApplicationService;
import com.yuemo.ai.chat.interfaces.dto.ContextResponse;
import com.yuemo.ai.chat.interfaces.dto.UpdateContextRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

/**
 * 应用上下文管理控制器（REST）。
 * <p>
 * 提供应用运行时上下文（context.json）的读取与部分更新接口。后端作为 SSOT， 前端启动时 GET 加载当前上下文（恢复上次工作现场），
 * 变更时 PATCH 部分更新。仅承载运行时上下文三项（theme/trustedWorkspaces 已迁入 ChatSettings）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["GET /api/context"] --> B["applicationService.getContext()"]
 *     B --> C["ContextResponse"]
 *     D["PATCH /api/context"] --> E["toCommand()"]
 *     E --> F["applicationService.updateContext()"]
 *     F --> G["ContextResponse"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/context")
public class ContextController {

	private final ContextApplicationService applicationService;

	public ContextController(ContextApplicationService applicationService) {
		this.applicationService = applicationService;
	}

	/** 获取应用上下文（GET /api/context） */
	@GetMapping
	public ContextResponse get() {
		return ContextResponse.from(applicationService.getContext());
	}

	/** 部分更新应用上下文（PATCH /api/context），未传字段保持原值 */
	@PatchMapping
	public ContextResponse update(@Valid @RequestBody UpdateContextRequest request) {
		UpdateContextCommand command = request.toCommand();
		AppContextResult result = applicationService.updateContext(command);
		return ContextResponse.from(result);
	}

}
