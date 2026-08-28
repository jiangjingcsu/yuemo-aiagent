package com.yuemo.ai.chat.interfaces.controller.core;

import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.interfaces.dto.ModelResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模型查询控制器。
 * <p>
 * 提供可用模型列表查询接口，按 provider 分组返回所有已配置的模型。
 * </p>
 */
@RestController
@RequestMapping("/api/models")
public class ModelController {

	private final SessionApplicationService applicationService;

	public ModelController(SessionApplicationService applicationService) {
		this.applicationService = applicationService;
	}

	/** 获取所有可用模型（按 provider 分组） */
	@GetMapping
	public ModelResponse list() {
		return ModelResponse.from(applicationService.listModels(), applicationService.defaultModel());
	}

}
