package com.yuemo.ai.chat.domain.model.chatcontext;

/**
 * 多模态媒体引用值对象。
 * <p>
 * 表示用户消息中携带的图片附件。支持两种形态：
 * <ul>
 * <li>url 形态（{@code image_url}）：远程 / 对象存储直链，mediaId 为 null</li>
 * <li>mediaId 形态（{@code image_base64}）：本地媒体文件引用，mimeType 非空，图片字节存于会话媒体目录，jsonl 只存引用</li>
 * </ul>
 * </p>
 * <p>
 * 设计理由：领域层不直接依赖 Spring AI {@code Media}，避免领域层耦合基础设施。 由
 * {@code ChatContextMessageConverter}（infra 层）在转换为 Spring AI 消息时把 {@code MediaRef} 转为
 * {@code Media.ofUrl(url)} 或按 {@code mediaId} 读取本地媒体字节后的 base64 形式。
 * </p>
 *
 * @param type 媒体类型（{@link #TYPE_IMAGE_URL} 或 {@link #TYPE_IMAGE_BASE64}）
 * @param url 媒体公网直链 URL（url 形态非空，mediaId 形态为 null）
 * @param mediaId 本地媒体文件引用 ID（mediaId 形态非空，url 形态为 null）
 * @param mimeType 媒体 MIME 类型（mediaId 形态非空，url 形态为 null）
 */
public record MediaRef(String type, String url, String mediaId, String mimeType) {

	/** 图片 URL 类型常量（对齐 OpenAI Chat 协议 image_url 块） */
	public static final String TYPE_IMAGE_URL = "image_url";

	/** 图片 base64 类型常量（本地媒体文件引用，字节存会话媒体目录） */
	public static final String TYPE_IMAGE_BASE64 = "image_base64";

	public MediaRef {
		// url 与 mediaId 至少一个非空
		if (url == null && mediaId == null) {
			throw new IllegalArgumentException("MediaRef 的 url 与 mediaId 至少一个非空");
		}
	}

	/** 创建图片 URL 引用（type 固定为 TYPE_IMAGE_URL，mediaId 为 null） */
	public static MediaRef imageRef(String url) {
		return new MediaRef(TYPE_IMAGE_URL, url, null, null);
	}

	/** 创建本地媒体文件引用（type 固定为 TYPE_IMAGE_BASE64，url 为 null，mediaId + mimeType 非空） */
	public static MediaRef imageBase64(String mediaId, String mimeType) {
		return new MediaRef(TYPE_IMAGE_BASE64, null, mediaId, mimeType);
	}

	/** 是否本地媒体文件引用形态（type 为 TYPE_IMAGE_BASE64） */
	public boolean isBase64() {
		return TYPE_IMAGE_BASE64.equals(type);
	}

}
