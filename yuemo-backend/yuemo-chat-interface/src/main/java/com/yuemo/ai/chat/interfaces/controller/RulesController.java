package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.dto.RuleResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 规则文件查询控制器。
 * <p>
 * 提供已加载规则文件列表查询接口（全局级 + 项目级叠加），设置页"Rules"tab 通过此接口展示规则文件内容。
 * </p>
 * <p>
 * 通过 {@link AdminApplicationService} 调用 domain 端口 {@code RuleFileProvider}，遵循 DDD 分层。
 * </p>
 */
@RestController
@RequestMapping("/api/rules")
public class RulesController {

	private final AdminApplicationService adminApplicationService;

	public RulesController(AdminApplicationService adminApplicationService) {
		this.adminApplicationService = adminApplicationService;
	}

	/**
	 * 获取规则文件列表（GET /api/rules?workspaceId=&lt;id&gt;）。
	 * @param workspaceId 工作区 ID；为空时仅返回全局级规则
	 */
	@GetMapping
	public RuleResponse list(@RequestParam(required = false) String workspaceId) {
		WorkspaceId wsId = workspaceId != null && !workspaceId.isBlank() ? WorkspaceId.of(workspaceId) : null;
		return RuleResponse.from(adminApplicationService.listRules(wsId));
	}

}
