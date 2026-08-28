package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingTestResult;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Embedding 向量化配置 Controller（providers 段）。
 * <p>
 * 对应前端设置页「Embedding 向量化」tab，管理 Embedding 提供商映射（选择由记忆配置
 * {@code memory.embeddingModel} 承担，本段不设默认模型）。PATCH 后通过
 * {@code EmbeddingConfigChangedEvent} 触发 {@code EmbeddingConfigChangedListener}：
 * 先 {@code EmbeddingProviderRegistry.reloadAndProbe()} 重建全部模型实例并探活 memory 段选择的模型，
 * 再由 {@code MemoryVectorStoreConfig.reload()} 按模型签名决定是否重建向量索引。
 * </p>
 * <p>
 * Embedding 段已统一纳入 {@link ConfigSegment} 体系，走通用
 * {@link AdminApplicationService#getSegment(ConfigSegment)}/{@code patchSegment(...)}
 * 路由（与 tts/asr 段一致）。无 yml 默认值，纯用户配置；无标量字段元数据
 * （providers 为整体替换的复杂对象）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/embedding"] --> B["getSegment(EMBEDDING) 返回 EmbeddingSegmentValue"]
 *     C["PATCH /api/config/embedding"] --> D["patchSegment(EMBEDDING, {providers: {...}})"]
 *     D --> E["写盘 + 发布 EmbeddingConfigChangedEvent"]
 *     E --> F["EmbeddingConfigChangedListener -> reloadAndProbe + 按签名重建索引"]
 *     G["POST /api/config/embedding/test"] --> H["testEmbedding 对文本 embed 一次"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/embedding")
public class EmbeddingConfigController {

	private final AdminApplicationService adminService;

	public EmbeddingConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 Embedding 段字段（providers，无元数据） */
	@GetMapping
	public SegmentResponse<EmbeddingSegmentValue> get() {
		return SegmentResponse.of((EmbeddingSegmentValue) adminService.getSegment(ConfigSegment.EMBEDDING),
				adminService.listSegmentMetadata(ConfigSegment.EMBEDDING));
	}

	/**
	 * PATCH Embedding 段字段。
	 * @param patches 相对段根路径，key 为整体替换：{@code {"providers": {...}}}
	 * @return 新 Embedding 段值
	 */
	@PatchMapping
	public EmbeddingSegmentValue patch(@RequestBody Map<String, Object> patches) {
		return (EmbeddingSegmentValue) adminService.patchSegment(ConfigSegment.EMBEDDING, patches);
	}

	/**
	 * 测试 Embedding 向量化（设置页"测试"按钮调用）。
	 * <p>
	 * 调用 {@link AdminApplicationService#testEmbedding} 对测试文本 embed 一次， 返回向量维度、前
	 * {@link EmbeddingTestResult#SAMPLE_SIZE} 维分量与耗时。失败时由全局异常处理器翻译为 500 + error message。
	 * </p>
	 * <p>
	 * ponytail: 用 Map 入参而非 record DTO，避免新增仅一个端点用的 DTO 类。{@code provider}/{@code model}
	 * 缺省走 memory.embeddingModel 选择，再兜底第一个 provider/model。
	 * </p>
	 * @param body {@code {"text": "...", "provider": "openai"（可选）, "model": "xxx"（可选）}}
	 * @return {@code {"dimensions": 1024, "sample": [...], "costMs": 120}}
	 */
	@PostMapping("/test")
	public EmbeddingTestResult test(@RequestBody Map<String, Object> body) {
		String text = body.get("text") == null ? "" : body.get("text").toString();
		Object providerRaw = body.get("provider");
		String provider = providerRaw == null || providerRaw.toString().isBlank() ? null : providerRaw.toString();
		Object modelRaw = body.get("model");
		String model = modelRaw == null || modelRaw.toString().isBlank() ? null : modelRaw.toString();
		return adminService.testEmbedding(text, provider, model);
	}

}
