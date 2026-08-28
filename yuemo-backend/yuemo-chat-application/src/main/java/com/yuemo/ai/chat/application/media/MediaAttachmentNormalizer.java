package com.yuemo.ai.chat.application.media;

import java.util.List;

import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.media.MediaStoragePort;

import org.springframework.stereotype.Component;

/**
 * 媒体附件规范化器 —— 发送侧 base64 附件 → 本地媒体引用的透明转换。
 * <p>
 * 在用户附件的 data URL（{@code data:<mime>;base64,<payload>}）进入会话历史之前， 调用
 * {@link MediaStoragePort#persistBase64} 把 base64 字节落盘为本地媒体文件，并把原引用替换为 {@code mediaId}
 * 形态的本地媒体引用，使 jsonl 只存引用、不再落盘 base64 字节。 url 附件（对象存储直链） 原样透传，不触达存储。
 * </p>
 * <p>
 * 由 {@code ChatStreamOrchestrator} 在 {@code appendUserMessage} 之前消费
 * {@code command.attachments()} 调用（仅本地消费，不改写 command），因此调用方无感。
 * </p>
 */
@Component
public class MediaAttachmentNormalizer {

	/** data URL 前缀（识别 base64 附件） */
	private static final String DATA_URL_PREFIX = "data:";

	private final MediaStoragePort mediaStoragePort;

	public MediaAttachmentNormalizer(MediaStoragePort mediaStoragePort) {
		this.mediaStoragePort = mediaStoragePort;
	}

	/**
	 * 规范化附件列表：base64 附件落盘为本地媒体引用并替换；url 附件与空列表原样透传。
	 * @param attachments 待规范化附件列表（可为 null 或空）
	 * @param sessionId 会话 ID（mediaId 归属的媒体目录作用域）
	 * @return 规范化后的附件列表
	 */
	public List<MediaRef> normalize(List<MediaRef> attachments, SessionId sessionId) {
		if (attachments == null || attachments.isEmpty()) {
			return attachments; // 空附件直接透传，避免创建新 List
		}
		return attachments.stream()
			.map(ref -> isBase64Attachment(ref) ? mediaStoragePort.persistBase64(ref.url(), sessionId) : ref)
			.toList();
	}

	/** 判断附件是否为 base64 形态（url 以 data: 开头） */
	private boolean isBase64Attachment(MediaRef ref) {
		String url = ref.url();
		return url != null && url.startsWith(DATA_URL_PREFIX);
	}

}
