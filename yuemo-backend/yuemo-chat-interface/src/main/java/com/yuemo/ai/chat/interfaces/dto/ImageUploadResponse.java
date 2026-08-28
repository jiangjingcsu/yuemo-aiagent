package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.domain.model.storage.StorageRef;

/**
 * 图片上传响应 DTO（interface 层）。
 * <p>
 * 由 {@code ImageUploadController} 在上传成功后返回给前端，仅包含对象存储公网直链 URL。
 * </p>
 *
 * @param url 公网直链 URL（可直接被 LLM 的 image_url 消费，前端可预览）
 */
public record ImageUploadResponse(String url) {

	/**
	 * 从对象存储引用派生响应 DTO。
	 * @param ref 存储引用（非 null）
	 * @return 响应 DTO
	 */
	public static ImageUploadResponse from(StorageRef ref) {
		return new ImageUploadResponse(ref.publicUrl());
	}

}
