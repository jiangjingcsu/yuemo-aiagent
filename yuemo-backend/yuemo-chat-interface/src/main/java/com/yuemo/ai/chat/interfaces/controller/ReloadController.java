package com.yuemo.ai.chat.interfaces.controller;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.interfaces.dto.ReloadResponse;

/**
 * 资源重载控制器。
 * <p>
 * 提供分资源 reload 端点，配置文件变更后无需重启应用即可刷新： models（ChatModel + ChatClient）、
 * agents、skills、tools、rules、yuemo-md。
 * </p>
 * <p>
 * 通过 {@link AdminApplicationService} 调用各 Registry/Provider 端口， 遵循 DDD 分层： interface 层 →
 * application 层 → domain 端口 → infrastructure 实现。
 * </p>
 */
@RestController
@RequestMapping("/api/admin/reload")
public class ReloadController {

	private final AdminApplicationService adminApplicationService;

	public ReloadController(AdminApplicationService adminApplicationService) {
		this.adminApplicationService = adminApplicationService;
	}

	/** 重载模型配置（ChatModel + ChatClient 全部重建） */
	@PostMapping("/models")
	public ReloadResponse reloadModels() {
		adminApplicationService.reloadModels();
		return ReloadResponse.ok("models");
	}

	/** 重载 Agent 定义（内置 + 用户级 + 清空项目级缓存） */
	@PostMapping("/agents")
	public ReloadResponse reloadAgents() {
		adminApplicationService.reloadAgents();
		return ReloadResponse.ok("agents");
	}

	/** 重载 Skill 定义（内置 + 用户级 + 清空项目级缓存） */
	@PostMapping("/skills")
	public ReloadResponse reloadSkills() {
		adminApplicationService.reloadSkills();
		return ReloadResponse.ok("skills");
	}

	/** 重载工具描述与 Schema（清空缓存，下次调用时重新读取配置文件） */
	@PostMapping("/tools")
	public ReloadResponse reloadTools() {
		adminApplicationService.reloadTools();
		return ReloadResponse.ok("tools");
	}

	/** 重载规则定义（全局重新读盘 + 清空所有 cwd 的项目级缓存，对齐 Skills/Agents 两步刷新） */
	@PostMapping("/rules")
	public ReloadResponse reloadRules() {
		adminApplicationService.reloadRules();
		return ReloadResponse.ok("rules");
	}

	/** 重载 Yuemo.md（全局重新读盘 + 清空所有 cwd 的项目级缓存） */
	@PostMapping("/yuemo-md")
	public ReloadResponse reloadYuemoMd() {
		adminApplicationService.reloadYuemoMd();
		return ReloadResponse.ok("yuemo-md");
	}

	/** 重载 TTS Provider（重建全部 TtsProvider 实例，手动编辑 settings.json 后生效） */
	@PostMapping("/tts")
	public ReloadResponse reloadTts() {
		adminApplicationService.reloadTts();
		return ReloadResponse.ok("tts");
	}

	/** 重载 ASR Provider（重建全部 AsrProvider 实例，手动编辑 settings.json 后生效） */
	@PostMapping("/asr")
	public ReloadResponse reloadAsr() {
		adminApplicationService.reloadAsr();
		return ReloadResponse.ok("asr");
	}

	/** 重载 Embedding Provider（重建全部 EmbeddingModel 实例，手动编辑 settings.json 后生效） */
	@PostMapping("/embedding")
	public ReloadResponse reloadEmbedding() {
		adminApplicationService.reloadEmbedding();
		return ReloadResponse.ok("embedding");
	}

}
