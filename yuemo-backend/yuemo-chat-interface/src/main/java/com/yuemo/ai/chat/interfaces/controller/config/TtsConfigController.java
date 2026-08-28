package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.TtsSegmentValue;
import com.yuemo.ai.chat.domain.port.tts.TtsProviderSupport;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * TTS 配置 Controller（enabled + defaultProvider + providers 段）。
 * <p>
 * 对应前端设置页「TTS 语音合成」tab，管理 TTS 提供商映射与默认 provider。 PATCH 后通过
 * {@code TtsConfigChangedEvent} 触发 {@code TtsProviderRegistry.reload()} 重建所有 TtsProvider 实例。
 * </p>
 * <p>
 * TTS 段已统一纳入 {@link ConfigSegment} 体系，走通用
 * {@link AdminApplicationService#getSegment(ConfigSegment)}/{@code patchSegment(...)}
 * 路由（与 model 段一致）。无 yml 默认值，不走 {@code ChatSettingsProvider} 合并；无标量字段元数据
 * （providers/defaultModel/enabled/bufferSizeChars 各为整体替换的复杂对象）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/tts"] --> B["getSegment(TTS) 返回 TtsSegmentValue"]
 *     C["PATCH /api/config/tts"] --> D["patchSegment(TTS, {providers: {...}})"]
 *     D --> E["写盘 + 发布 TtsConfigChangedEvent"]
 *     E --> F["TtsConfigChangedListener -> TtsProviderRegistry.reload"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/tts")
public class TtsConfigController {

	private final AdminApplicationService adminService;

	public TtsConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 TTS 段三字段（enabled + defaultProvider + providers，无元数据） */
	@GetMapping
	public SegmentResponse<TtsSegmentValue> get() {
		return SegmentResponse.of((TtsSegmentValue) adminService.getSegment(ConfigSegment.TTS),
				adminService.listSegmentMetadata(ConfigSegment.TTS));
	}

	/**
	 * PATCH TTS 段字段。
	 * @param patches 相对段根路径，三个 key 各为整体替换：{@code {"enabled": true}}、
	 * {@code {"defaultProvider": "dashscope"}}、{@code {"providers": {...}}}
	 * @return 新 TTS 段值
	 */
	@PatchMapping
	public TtsSegmentValue patch(@RequestBody Map<String, Object> patches) {
		return (TtsSegmentValue) adminService.patchSegment(ConfigSegment.TTS, patches);
	}

	/**
	 * 测试 TTS 合成（设置页"测试播放"按钮调用）。
	 * <p>
	 * 调用 {@link AdminApplicationService#testTts} 同步合成文本为音频字节，Base64 编码后返回。 失败时由全局异常处理器
	 * 翻译为 500 + error message。前端拿到 {@code audioBase64} 后用 {@code useTtsAudioPlayer} 解码播放。
	 * </p>
	 * <p>
	 * ponytail: 用 Map 入参而非 record DTO，避免新增仅一个端点用的 DTO 类。{@code provider}/{@code model}
	 * 缺省走 defaultModel。
	 * </p>
	 * @param body {@code {"text": "...", "provider": "dashscope"（可选）, "model":
	 * "xxx"（可选）}}
	 * @return {@code {"audioBase64": "..."}}
	 */
	@PostMapping("/test")
	public Map<String, String> test(@RequestBody Map<String, Object> body) {
		String text = body.get("text") == null ? "" : body.get("text").toString();
		Object providerRaw = body.get("provider");
		String provider = providerRaw == null || providerRaw.toString().isBlank() ? null : providerRaw.toString();
		Object modelRaw = body.get("model");
		String model = modelRaw == null || modelRaw.toString().isBlank() ? null : modelRaw.toString();
		byte[] audio = adminService.testTts(text, provider, model);
		String audioBase64 = Base64.getEncoder().encodeToString(audio);
		return Map.of("audioBase64", audioBase64);
	}

	/**
	 * 枚举「系统播报」可用的系统音色名（设置页音色字段下拉）。
	 * <p>
	 * 委派 {@link AdminApplicationService#listSystemVoices()}（Windows→SAPI5、macOS→say）， 返回
	 * {@code {"voices": [...]}}；不支持的系统或系统无音色时为空数组。
	 * </p>
	 * @return {@code {"voices": ["", ...]}}
	 */
	@GetMapping("/system-voices")
	public Map<String, List<String>> systemVoices() {
		return Map.of("voices", adminService.listSystemVoices());
	}

	/**
	 * 获取所有已配置 TTS provider 的环境自检结果（设置页 provider 卡片展示"是否支持 + 原因 + 引导"）。
	 * <p>
	 * 返回 {@code Map<providerKey, TtsProviderSupport>}，前端在加载 TTS 配置页或选中某 provider 时调用，
	 * 提前提示缺失的运行时依赖（如 edge-tts 未安装），而非等测试播放时才报错。
	 * </p>
	 * @return {@code {"dashscope": {"supported": true}, "edge-tts": {"supported": false,
	 * "reason": "...", "guidance": "..."}}}
	 */
	@GetMapping("/status")
	public Map<String, TtsProviderSupport> status() {
		return adminService.listTtsProviderSupport();
	}

}
