package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.interfaces.dto.HealthResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康检查控制器。
 * <p>
 * 提供 GET /health 接口，固定返回 up 状态，供网关/探针探测服务存活。 ponytail: 简化处理，当前不检查任何依赖；后续可扩展为检查
 * DB/Redis/AI 网关连通性后再返回真实状态。
 * </p>
 */
@RestController
@RequestMapping("/health")
public class HealthController {

	/** 健康检查 */
	@GetMapping
	public HealthResponse health() {
		return HealthResponse.up();
	}

}
