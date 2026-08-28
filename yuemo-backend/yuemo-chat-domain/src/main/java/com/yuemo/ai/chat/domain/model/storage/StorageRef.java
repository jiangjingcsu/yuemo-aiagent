package com.yuemo.ai.chat.domain.model.storage;

/**
 * 对象存储引用值对象：上传产物，作为本地消费与远程消费的统一媒介。
 * <p>
 * {@code objectKey} 用于进程内取字节（{@code ObjectStoragePort.loadBytes(ref)}），走内网 endpoint（零
 * HTTP）； {@code publicUrl} 供远程消费者（多模态 LLM、ASR provider、前端展示）自行公网拉取。
 * </p>
 *
 * @param objectKey 对象存储内的 key（如 {@code yuemoimg_xxx.png}）
 * @param publicUrl 公网直链 URL（如 {@code https://host/bucket/yuemoimg_xxx.png}）
 */
public record StorageRef(String objectKey, String publicUrl) {
}
