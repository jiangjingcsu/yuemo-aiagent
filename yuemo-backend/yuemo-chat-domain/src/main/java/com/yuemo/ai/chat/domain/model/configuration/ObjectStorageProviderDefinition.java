package com.yuemo.ai.chat.domain.model.configuration;

/**
 * 单个对象存储后端定义（对应 settings.json 的 {@code objectStorage.providers.<key>}）。
 * <p>
 * {@code type} 驱动 {@code ObjectStorageFactory} 创建对应实现（如 "minio"/"aliyun-oss"）。 新增后端类型只需加
 * factory case + 实现类，不改配置结构。
 * </p>
 *
 * @param type 后端类型（如 "minio"、"aliyun-oss"），驱动 factory 创建
 * @param endpoint S3 API 端点（内网上传地址，如 http://<minio-endpoint>:9000）
 * @param accessKey 访问密钥
 * @param secretKey 密钥
 * @param buckets 桶配置（图片/音频可分桶）
 * @param publicBaseUrl 公网直链基址（拼 {bucket}/{objectKey} 作为公网 URL）
 * @param timeoutMs 上传 HTTP 调用超时（毫秒）
 * @param maxBytes 单文件字节上限
 */
public record ObjectStorageProviderDefinition(String type, String endpoint, String accessKey, String secretKey,
		Buckets buckets, String publicBaseUrl, Integer timeoutMs, Long maxBytes) {

	/**
	 * 桶配置：图片与音频可使用不同 bucket。
	 *
	 * @param image 图片 bucket 名
	 * @param audio 音频 bucket 名（可与 image 相同）
	 */
	public record Buckets(String image, String audio) {
	}

	public ObjectStorageProviderDefinition {
		if (type == null || type.isBlank()) {
			throw new IllegalArgumentException("type 不能为空");
		}
	}

	/** accessKey 是否已配置（非 null 且非空白） */
	public boolean hasAccessKey() {
		return accessKey != null && !accessKey.isBlank();
	}

	/** 单文件字节上限默认值（5MB，对齐原 ObjectStorageFactory 默认值） */
	public static final long DEFAULT_MAX_BYTES = 5_242_880L;

	/** 单文件字节上限（未配置时使用默认值，调用方无需判空） */
	public long maxBytesOrDefault() {
		return maxBytes != null ? maxBytes : DEFAULT_MAX_BYTES;
	}
}
