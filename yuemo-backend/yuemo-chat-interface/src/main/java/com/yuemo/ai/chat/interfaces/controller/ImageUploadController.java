package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.storage.StorageCategory;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;
import com.yuemo.ai.chat.domain.port.storage.ObjectStorageResolver;
import com.yuemo.ai.chat.interfaces.dto.ImageUploadResponse;
import lombok.extern.slf4j.Slf4j;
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
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 图片上传控制器（REST）。
 * <p>
 * 对外提供 {@code POST /api/images}，接收 {@code multipart/form-data} 图片文件， 委托
 * {@link ObjectStoragePort} 上传为公网直链 URL 返回。后端统一持有对象存储凭证，前端不接触 key。
 * </p>
 * <p>
 * 上传不依赖 session：草稿态（尚未创建后端会话）也能上传图片，图片 URL 仅作为普通附件在发送消息时随
 * {@code AdmitPromptRequest.attachments} 传入 LLM。
 * </p>
 * <p>
 * WebFlux 响应式实现：{@link FilePart#content()} 返回 {@code Flux<DataBuffer>}，用
 * {@link DataBufferUtils#join} 聚合为单个缓冲区后读为 {@code byte[]}；阻塞的对象存储上传调用切到
 * {@link Schedulers#boundedElastic} 执行，避免阻塞 Netty 事件循环线程。
 * </p>
 */
@RestController
@Slf4j
public class ImageUploadController {

	/** MediaType 的 type 部分，图片固定为 "image"（image/png、image/jpeg 等） */
	private static final String IMAGE_TYPE = "image";

	private final ObjectStorageResolver resolver;

	public ImageUploadController(ObjectStorageResolver resolver) {
		this.resolver = resolver;
	}

	/**
	 * 上传图片到对象存储，返回直链 URL。
	 * <p>
	 * 校验链：Content-Type 为 image/* → 文件非空 → 调用对象存储上传。任一校验失败抛 {@link BusinessException}， 由
	 * {@code GlobalExceptionHandler} 统一翻译为对应 HTTP 状态码。
	 * </p>
	 * <p>
	 * 不依赖 session：无论会话是否已创建均可上传，图片 URL 作为普通附件在消息发送时随 attachments 传入 LLM。
	 * </p>
	 * @param filePart multipart 文件分片（字段名 "file"）
	 * @param provider 对象存储 provider key（可为空，缺省时由注册表回退到第一个已配置 provider）
	 * @return 200 + 上传结果（url）
	 */
	@PostMapping(value = "/api/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public Mono<ResponseEntity<ImageUploadResponse>> upload(@RequestPart("file") FilePart filePart,
			@RequestParam(name = "provider", required = false) String provider) {
		// 校验 Content-Type 为 image/*（非法抛 BAD_REQUEST → 400）
		MediaType contentType = filePart.headers().getContentType();
		if (contentType == null || !IMAGE_TYPE.equalsIgnoreCase(contentType.getType())) {
			throw new BusinessException(AppError.BAD_REQUEST, "文件类型非法，仅支持图片（image/*）");
		}
		// 读取文件字节 → 切到 boundedElastic 执行阻塞上传 → 返回结果
		return DataBufferUtils.join(filePart.content())
			.map(this::toBytes)
			// 文件内容为空（0 字节）时 join 返回 empty Mono，转为错误信号
			.switchIfEmpty(Mono.error(new BusinessException(AppError.BAD_REQUEST, "上传文件为空")))
			.publishOn(Schedulers.boundedElastic())
			.map(bytes -> {
				StorageRef ref = resolver.resolve(blankToNull(provider))
					.upload(bytes, filePart.filename(), StorageCategory.IMAGE);
				return ResponseEntity.ok(ImageUploadResponse.from(ref));
			});
	}

	/** 空白字符串归一为 null（provider 缺省走回退逻辑） */
	private static String blankToNull(String value) {
		return StringUtils.hasText(value) ? value : null;
	}

	/**
	 * 把 {@link DataBuffer} 读为 {@code byte[]} 并释放缓冲区。
	 * <p>
	 * 必须调用 {@link DataBufferUtils#release} 归还缓冲区，避免 Netty 直接内存泄漏（PooledByteBufAllocator
	 * 场景下未释放的 direct buffer 会逐步耗尽内存）。
	 * </p>
	 */
	private byte[] toBytes(DataBuffer dataBuffer) {
		byte[] bytes = new byte[dataBuffer.readableByteCount()];
		dataBuffer.read(bytes);
		DataBufferUtils.release(dataBuffer);
		return bytes;
	}

}
