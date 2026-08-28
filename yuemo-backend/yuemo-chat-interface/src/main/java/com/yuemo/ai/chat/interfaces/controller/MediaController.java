package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.media.MediaStoragePort;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 会话媒体读取控制器（REST）。
 * <p>
 * 对外提供 {@code GET /api/sessions/{sid}/media/{mediaId}}，读取本地媒体存储中的图片字节， 供前端历史消息图片回放（base64
 * 模式，见设计文档 §4）。媒体文件存于 {@code <sessionDir>/media/<mediaId>.<ext>}，jsonl 事件流只存
 * {@code mediaId} 引用。
 * </p>
 * <p>
 * WebFlux 响应式实现：阻塞的本地文件读取委托 {@link MediaStoragePort#loadBytes}， 用
 * {@link Mono#fromCallable} + {@link Schedulers#boundedElastic} 切到弹性线程池执行， 避免阻塞 Netty
 * 事件循环线程（对齐 {@link ImageUploadController} 惯例，禁止在 eventloop 上 blockLast）。
 * </p>
 * <p>
 * 会话删除清理核对：媒体目录（{@code <sessionDir>/media}）收敛在会话独立目录下，
 * {@code SessionApplicationService.deleteSession} →
 * {@code SessionStorageCleaner.deleteSessionDir} 已递归删除整个 {@code <sessionDir>}（含
 * subagents/ 子树），媒体目录随之一并删除，无需再调用 {@link MediaStoragePort#deleteBySession}。
 * </p>
 */
@RestController
@Slf4j
@RequestMapping("/api/sessions/{sid}/media")
public class MediaController {

	/** 本地媒体文件 ID 前缀（mediaId = media_ + OrderedId，对齐 LocalMediaStorage） */
	private static final String MEDIA_ID_PREFIX = "media_";

	/**
	 * 默认图片 MIME 类型。
	 * <p>
	 * ponytail: mediaId 形如 {@code media_<base36>-<base36>}（见 {@code OrderedId}），不含文件扩展名，
	 * 且 {@link MediaStoragePort#loadBytes} 只返回字节不暴露文件名，读取端点无法精确推断 mimeType， 统一回退
	 * image/jpeg。图片场景浏览器会做内容嗅探，误标 jpeg 不影响展示。 天花板：若未来需精确
	 * Content-Type，需端口增加返回扩展名的能力或请求路径携带 mimeType。
	 * </p>
	 */
	private static final MediaType DEFAULT_IMAGE_MEDIA_TYPE = MediaType.IMAGE_JPEG;

	private final MediaStoragePort mediaStoragePort;

	private final SessionRepository sessionRepository;

	public MediaController(MediaStoragePort mediaStoragePort, SessionRepository sessionRepository) {
		this.mediaStoragePort = mediaStoragePort;
		this.sessionRepository = sessionRepository;
	}

	/**
	 * 读取会话媒体图片字节。
	 * <p>
	 * 校验链：mediaId 合法性（非空 + media_ 前缀，非法抛 BAD_REQUEST → 400）→ 会话存在性 （复用
	 * {@link SessionRepository#loadMeta}，不存在抛 SESSION_NOT_FOUND → 404）→ 委托
	 * {@link MediaStoragePort#loadBytes} 读字节（文件缺失抛 IllegalStateException， 由全局异常处理器兜底翻译为
	 * 500）。
	 * </p>
	 * @param sid 会话 ID
	 * @param mediaId 媒体引用 ID（media_ 前缀）
	 * @return 200 + 图片字节（Content-Type 默认 image/jpeg）
	 */
	@GetMapping("/{mediaId}")
	public Mono<ResponseEntity<byte[]>> getMedia(@PathVariable String sid, @PathVariable String mediaId) {
		// mediaId 信任边界校验：非空 + media_ 前缀（非法抛 BAD_REQUEST → 400）
		if (mediaId == null || !mediaId.startsWith(MEDIA_ID_PREFIX)) {
			throw new BusinessException(AppError.BAD_REQUEST, "mediaId 非法，必须以 media_ 前缀开头");
		}
		SessionId sessionId = SessionId.of(sid);
		// 会话存在性校验：不存在抛 SESSION_NOT_FOUND（GlobalExceptionHandler 翻译为 404）
		sessionRepository.loadMeta(sessionId)
			.orElseThrow(() -> new BusinessException(AppError.SESSION_NOT_FOUND, sessionId));
		// 阻塞的本地文件读取切到 boundedElastic 执行，避免阻塞 Netty 事件循环（对齐 ImageUploadController 惯例）
		return Mono.fromCallable(() -> mediaStoragePort.loadBytes(MediaRef.imageBase64(mediaId, null), sessionId))
			.subscribeOn(Schedulers.boundedElastic())
			.map(bytes -> ResponseEntity.ok().contentType(DEFAULT_IMAGE_MEDIA_TYPE).body(bytes));
	}

}
