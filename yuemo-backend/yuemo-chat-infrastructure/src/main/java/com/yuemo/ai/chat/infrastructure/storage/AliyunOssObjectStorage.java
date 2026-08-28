package com.yuemo.ai.chat.infrastructure.storage;

import com.yuemo.ai.chat.domain.model.storage.StorageCategory;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;

/**
 * 阿里云 OSS 对象存储实现（stub，后续完善）。
 * <p>
 * ponytail: 当前仅占位，具体 OSS SDK 集成留待后续。先让 {@link ObjectStorageFactory} 能创建实例不抛错。
 * 天花板：{@link #upload}/{@link #loadBytes}/{@link #resolveRef} 当前抛
 * {@link UnsupportedOperationException}，实际使用前需补全 OSS SDK 调用； {@link #isConfigured()} 恒为
 * false，Registry 不会选它作当前后端（除非显式配置且后续补全）。
 * </p>
 */
public class AliyunOssObjectStorage implements ObjectStoragePort {

	@Override
	public StorageRef upload(byte[] bytes, String filename, StorageCategory category) {
		throw new UnsupportedOperationException("阿里云 OSS 尚未实现，请使用 minio");
	}

	@Override
	public byte[] loadBytes(StorageRef ref) {
		throw new UnsupportedOperationException("阿里云 OSS 尚未实现，请使用 minio");
	}

	@Override
	public StorageRef resolveRef(String publicUrl) {
		throw new UnsupportedOperationException("阿里云 OSS 尚未实现，请使用 minio");
	}

	@Override
	public boolean isConfigured() {
		return false;
	}

}
