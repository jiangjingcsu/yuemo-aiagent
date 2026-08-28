package com.yuemo.ai.chat.domain.model.audio;

/**
 * 音频资源引用：上传产物，作为本地消费与远程消费的统一媒介。
 * <p>
 * {@code objectKey} 用于进程内取字节（{@code ObjectStoragePort.loadBytes(StorageRef)}，走对象存储内网
 * endpoint，零 HTTP）； {@code publicUrl} 供远程消费者（多模态 LLM、前端展示）自行公网拉取，后端 ASR provider 永不下载此
 * URL。
 * </p>
 *
 * @param objectKey 对象存储内的 key（如
 * {@code yuemoaudio_msk994ag-1.wav}），ObjectStoragePort.loadBytes 据此取字节
 * @param publicUrl 公网直链 URL（如
 * {@code https://oss.example.com/bucket/yuemoaudio_xxx.wav}），供远程消费者
 */
public record AudioRef(String objectKey, String publicUrl) {
}
