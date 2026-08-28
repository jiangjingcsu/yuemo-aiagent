package com.yuemo.ai.chat.interfaces.controller;

import java.util.Map;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.audio.AudioRef;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;
import com.yuemo.ai.chat.domain.port.asr.AsrTranscriber;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ASR 转写控制器（REST），为前端语音输入链路提供音频转文字能力。
 * <p>
 * 对外提供 {@code POST /api/asr/transcribe}，入参 {@code audioUrl}（由 {@link AudioUploadController}
 * 上传得到的公网直链），调 {@link AsrTranscriber#transcribe} 同步转写为文字返回。
 * </p>
 * <p>
 * 依赖 domain 端口 {@link AsrTranscriber} 而非 infrastructure 实现类，避免 interface → infrastructure 跨层依赖
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["POST /api/asr/transcribe"] --> B["AsrTranscriber.transcribe(audioUrl, provider, model)"]
 *     B --> C["AsrStreamingService → DashScope WebSocket"]
 *     C --> D["返回 {text}"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/asr")
public class AsrTranscribeController {

	private final AsrTranscriber asrTranscriber;

	private final ObjectStoragePort storage;

	public AsrTranscribeController(AsrTranscriber asrTranscriber, ObjectStoragePort storage) {
		this.asrTranscriber = asrTranscriber;
		this.storage = storage;
	}

	/**
	 * 转写音频为文字。
	 * <p>
	 * 支持两种 delivery：
	 * <ul>
	 * <li>{@code audioBase64}：base64 编码的音频数据，不经对象存储（推荐：省去上传往返）</li>
	 * <li>{@code audioUrl}：上传对象存储后得到的公网直链（由 {@link AudioUploadController} 上传产物）</li>
	 * </ul>
	 * 两者至少传一个，{@code audioBase64} 优先。
	 * </p>
	 * @param body {@code {"audioBase64": "...", "audioUrl": "...", "provider":
	 * "dashscope"（可选）, "model": "xxx"（可选）}}
	 * @return {@code {"text": "..."}}（转写后的完整文本）
	 */
	@PostMapping("/transcribe")
	public Map<String, String> transcribe(@RequestBody Map<String, Object> body) {
		Object providerRaw = body.get("provider");
		String provider = providerRaw == null || providerRaw.toString().isBlank() ? null : providerRaw.toString();
		Object modelRaw = body.get("model");
		String model = modelRaw == null || modelRaw.toString().isBlank() ? null : modelRaw.toString();

		// delivery=base64 优先：前端直接 base64 编码推送，省去上传对象存储的往返
		String audioBase64 = body.get("audioBase64") == null ? "" : body.get("audioBase64").toString();
		if (!audioBase64.isBlank()) {
			String text = asrTranscriber.transcribeBase64(audioBase64, provider, model);
			return Map.of("text", text);
		}

		// delivery=url：从对象存储 publicUrl 反解 StorageRef 后转 AudioRef 传给 ASR 转写器
		String audioUrl = body.get("audioUrl") == null ? "" : body.get("audioUrl").toString();
		if (audioUrl.isBlank()) {
			throw new BusinessException(AppError.BAD_REQUEST, "audioBase64 与 audioUrl 不能同时为空");
		}
		StorageRef storageRef = storage.resolveRef(audioUrl);
		AudioRef audioRef = new AudioRef(storageRef.objectKey(), storageRef.publicUrl());
		String text = asrTranscriber.transcribe(audioRef, provider, model);
		return Map.of("text", text);
	}

}
