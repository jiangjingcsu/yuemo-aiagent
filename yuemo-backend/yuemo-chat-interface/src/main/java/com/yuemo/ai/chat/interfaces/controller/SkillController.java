package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.dto.SkillResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Skill 查询控制器。
 * <p>
 * 提供已注册 Skill 列表查询接口，返回所有已加载的 Skill 定义（内置 + 全局级 + 项目级，按 priority 覆盖合并）。 设置页通过此接口展示 Skill
 * 列表，前端按 source 字段区分来源（EMBEDDED/GLOBAL/PROJECT）。 通过 {@code ?workspaceId=} 参数定位当前激活工作区，
 * 加载项目级 Skill。
 * </p>
 */
@RestController
@RequestMapping("/api/skills")
public class SkillController {

	private final AdminApplicationService adminApplicationService;

	public SkillController(AdminApplicationService adminApplicationService) {
		this.adminApplicationService = adminApplicationService;
	}

	/**
	 * 获取所有已注册 Skill。
	 * @param workspaceId 工作区 ID；为空时仅返回内置+全局级
	 */
	@GetMapping
	public SkillResponse list(@RequestParam(required = false) String workspaceId) {
		WorkspaceId wsId = workspaceId != null && !workspaceId.isBlank() ? WorkspaceId.of(workspaceId) : null;
		return SkillResponse.from(adminApplicationService.listSkills(wsId));
	}

}
