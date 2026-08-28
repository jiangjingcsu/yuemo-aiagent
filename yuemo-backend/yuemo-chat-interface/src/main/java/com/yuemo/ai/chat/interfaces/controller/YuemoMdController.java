package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.dto.YuemoMdResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Yuemo.md 查询控制器。
 * <p>
 * 提供 Yuemo.md 文件内容查询接口（全局级 + 项目级各自独立保留），设置页"Yuemo.md"tab 通过此接口展示文件内容。
 * </p>
 * <p>
 * 通过 {@link AdminApplicationService} 调用 domain 端口 {@code YuemoMdProvider}，遵循 DDD 分层。
 * </p>
 */
@RestController
@RequestMapping("/api/yuemo-md")
public class YuemoMdController {

	private final AdminApplicationService adminApplicationService;

	public YuemoMdController(AdminApplicationService adminApplicationService) {
		this.adminApplicationService = adminApplicationService;
	}

	/**
	 * 获取 Yuemo.md 内容（GET /api/yuemo-md?workspaceId=&lt;id&gt;）。
	 * @param workspaceId 工作区 ID；为空时仅返回全局级
	 */
	@GetMapping
	public YuemoMdResponse list(@RequestParam(required = false) String workspaceId) {
		WorkspaceId wsId = workspaceId != null && !workspaceId.isBlank() ? WorkspaceId.of(workspaceId) : null;
		return YuemoMdResponse.from(adminApplicationService.listYuemoMd(wsId));
	}

}
