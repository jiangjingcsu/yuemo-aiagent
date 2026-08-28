package com.yuemo.ai.chat.domain.port.storage;

import com.yuemo.ai.chat.domain.model.storage.StorageCategory;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;

/**
 * 统一对象存储端口：抽象"存取文件字节"能力，使存储后端（MinIO/阿里 OSS）可替换。
 * <p>
 * 替代原 {@code ImageUploadPort}、{@code AudioUploadPort}、{@code AudioStorage} 三个端口，
 * 统一承载图片与音频的 put/get/resolveRef 能力。由 {@code ObjectStorageFactory} 按 type 创建实例。
 * </p>
 * <p>
 * 三个职责：
 * <ul>
 * <li>{@link #upload}：上传字节到对象存储，按类别分桶/分前缀，返回 StorageRef</li>
 * <li>{@link #loadBytes}：进程内取字节（走内网 endpoint，零 HTTP），供本地消费者（ASR provider）</li>
 * <li>{@link #resolveRef}：从 publicUrl 反解 StorageRef，供 Controller 把 HTTP 入参转为
 * StorageRef</li>
 * </ul>
 * </p>
 */
public interface ObjectStoragePort {

	/**
	 * 上传字节到对象存储。
	 * @param bytes 文件字节数组
	 * @param filename 原始文件名（用于推断扩展名与 Content-Type）
	 * @param category 存储类别（IMAGE/AUDIO，决定 bucket 或 objectKey 前缀）
	 * @return 存储引用（objectKey + publicUrl）
	 */
	StorageRef upload(byte[] bytes, String filename, StorageCategory category);

	/**
	 * 进程内取字节（走对象存储 SDK 内网 endpoint，零 HTTP，不经 publicUrl）。
	 * @param ref 存储引用（用其 objectKey 取字节）
	 * @return 文件字节数组
	 */
	byte[] loadBytes(StorageRef ref);

	/**
	 * 从 publicUrl 反解 StorageRef（提取 objectKey）。
	 * @param publicUrl 上传响应中返回的公网直链
	 * @return 对应的 StorageRef
	 */
	StorageRef resolveRef(String publicUrl);

	/**
	 * 是否已配置（endpoint/accessKey 等非空）。
	 * <p>
	 * delivery=url 场景调用前检查，未配置时抛业务异常而非 NPE。
	 * </p>
	 */
	boolean isConfigured();

}
