package com.yuemo.ai.chat.interfaces.controller;

import java.util.Map;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.storage.StorageCategory;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;
import com.yuemo.ai.chat.domain.port.storage.ObjectStorageResolver;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 音频上传控制器（REST），为 ASR 语音输入链路提供公网直链 URL。
 * <p>
 * 对外提供 {@code POST /api/audio}，接收 {@code multipart/form-data} 音频文件，委托
 * {@link ObjectStoragePort} 上传为公网直链 URL 返回。后端统一持有对象存储凭证，前端不接触 key。
 * </p>
 * <p>
 * 不依赖 session：草稿态也可上传，音频 URL 随即用于调用 {@code /api/asr/transcribe} 转写。
 * 与 {@link ImageUploadController} 对称但独立，因 {@code /api/images} 限制 image MIME。
 * </p>
 * <p>
 * WebFlux 响应式实现：阻塞的对象存储上传切到 {@link Schedulers#boundedElastic} 执行，避免阻塞 Netty 事件循环。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["POST /api/audio"] --> B{"Content-Type 为 audio/*?"}
 *     B -- 否 --> R1["抛 BAD_REQUEST (400)"]
 *     B -- 是 --> C["DataBufferUtils.join 读取字节"]
 *     C --> D{"字节非空?"}
 *     D -- 否 --> R2["抛 BAD_REQUEST (400)"]
 *     D -- 是 --> E["publishOn boundedElastic 调用 ObjectStoragePort.upload"]
 *     E --> F{"上传成功?"}
 *     F -- 否 --> R3["抛异常"]
 *     F -- 是 --> G["返回 200 + {url}"]
 * ```
 * @formatter:on
 */
@RestController
@Slf4j
public class AudioUploadController {

	/** MediaType 的 type 部分，音频固定为 "audio"（audio/wav、audio/mpeg 等） */
	private static final String AUDIO_TYPE = "audio";

	private final ObjectStorageResolver resolver;

	public AudioUploadController(ObjectStorageResolver resolver) {
		this.resolver = resolver;
	}

	/**
	 * 上传音频到对象存储，返回公网直链 URL。
	 * <p>
	 * 校验链：Content-Type 为 audio/* → 文件非空 → 调用对象存储上传。任一校验失败抛 {@link BusinessException}。
	 * </p>
	 * @param filePart multipart 音频文件（字段名 "file"）
	 * @param provider 对象存储 provider key（可为空，缺省时由注册表回退到第一个已配置 provider）
	 * @return 200 + {@code {"url": "..."}}（公网直链，供 ASR 转写下载）
	 */
	@PostMapping(value = "/api/audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public Mono<ResponseEntity<Map<String, String>>> upload(@RequestPart("file") FilePart filePart,
			@RequestParam(name = "provider", required = false) String provider) {
		MediaType contentType = filePart.headers().getContentType();
		if (contentType == null || !AUDIO_TYPE.equalsIgnoreCase(contentType.getType())) {
			throw new BusinessException(AppError.BAD_REQUEST, "文件类型非法，仅支持音频（audio/*）");
		}
		return DataBufferUtils.join(filePart.content())
			.map(this::toBytes)
			.switchIfEmpty(Mono.error(new BusinessException(AppError.BAD_REQUEST, "上传音频为空")))
			.publishOn(Schedulers.boundedElastic())
			.map(bytes -> {
				StorageRef ref = resolver.resolve(blankToNull(provider))
					.upload(bytes, filePart.filename(), StorageCategory.AUDIO);
				return ResponseEntity.ok(Map.of("url", ref.publicUrl()));
			});
	}

	/** 空白字符串归一为 null（provider 缺省走回退逻辑） */
	private static String blankToNull(String value) {
		return StringUtils.hasText(value) ? value : null;
	}

	/**
	 * 把 {@link DataBuffer} 读为 {@code byte[]} 并释放缓冲区。
	 * <p>
	 * 必须调用 {@link DataBufferUtils#release} 归还缓冲区，避免 Netty 直接内存泄漏。
	 * </p>
	 */
	private byte[] toBytes(DataBuffer dataBuffer) {
		byte[] bytes = new byte[dataBuffer.readableByteCount()];
		dataBuffer.read(bytes);
		DataBufferUtils.release(dataBuffer);
		return bytes;
	}

}
