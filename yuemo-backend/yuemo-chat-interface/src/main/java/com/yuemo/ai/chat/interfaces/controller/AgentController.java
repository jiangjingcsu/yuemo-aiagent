package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.dto.AgentResponse;
import com.yuemo.ai.chat.interfaces.dto.AgentTemplateResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 查询控制器。
 * <p>
 * 提供已注册 Agent 列表查询接口，返回所有已加载的 Agent 定义（内置 + 全局级 + 项目级，按 priority 覆盖合并）。 默认过滤 hidden
 * Agent；设置页可通过 {@code ?includeHidden=true} 拿到含 hidden 的完整列表。 通过 {@code ?workspaceId=}
 * 参数定位当前激活工作区， 加载项目级 Agent。
 * </p>
 * <p>
 * 另提供 {@code GET /api/agents/template} 返回 Agent 定义模板（骨架字符串），供前端展示供用户参考如何手写 agent.md。
 * </p>
 */
@RestController
@RequestMapping("/api/agents")
public class AgentController {

	private final AdminApplicationService adminApplicationService;

	public AgentController(AdminApplicationService adminApplicationService) {
		this.adminApplicationService = adminApplicationService;
	}

	/**
	 * 获取所有已注册 Agent。
	 * @param includeHidden 是否包含 hidden Agent（默认 false，向后兼容）
	 * @param workspaceId 工作区 ID；为空时仅返回内置+全局级
	 */
	@GetMapping
	public AgentResponse list(@RequestParam(defaultValue = "false") boolean includeHidden,
			@RequestParam(required = false) String workspaceId) {
		WorkspaceId wsId = workspaceId != null && !workspaceId.isBlank() ? WorkspaceId.of(workspaceId) : null;
		return AgentResponse.from(adminApplicationService.listAgents(includeHidden, wsId),
				adminApplicationService.listTools());
	}

	/**
	 * 获取 Agent 定义模板（骨架字符串）。
	 * <p>
	 * 设置页"Agents"tab 通过此接口展示模板，供用户参考如何手写 agent.md。 模板含全字段示例与中文注释，可直接被加载器解析。
	 * </p>
	 */
	@GetMapping("/template")
	public AgentTemplateResponse template() {
		return new AgentTemplateResponse(adminApplicationService.getAgentTemplate());
	}

}
