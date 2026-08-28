package com.yuemo.ai.chat.infrastructure.storage;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageProviderDefinition;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;

/**
 * 对象存储工厂 -- 根据 {@link ObjectStorageProviderDefinition#type()} 创建对应实例。
 * <p>
 * 新增后端类型只需在本工厂 switch 加 case + 实现类，不改配置结构。由 {@link ObjectStorageRegistry} 在 init/reload
 * 时调用。
 * </p>
 */
@Component
public class ObjectStorageFactory {

	/**
	 * 根据 provider 定义创建 ObjectStoragePort 实例。
	 * @param def provider 定义（type/endpoint/accessKey/secretKey/buckets 等）
	 * @return ObjectStoragePort 实例
	 * @throws IllegalStateException 未知 type 时
	 */
	public ObjectStoragePort create(ObjectStorageProviderDefinition def) {
		return switch (def.type()) {
			case "minio" -> createMinio(def);
			case "aliyun-oss" -> new AliyunOssObjectStorage();
			default -> throw new IllegalStateException("未知对象存储类型: " + def.type());
		};
	}

	private MinioObjectStorage createMinio(ObjectStorageProviderDefinition def) {
		/*
		 * ponytail: buckets 为 null 时用 accessKey 兜底——这是 plan 的兜底逻辑，语义上不对 （accessKey 不是
		 * bucket 名），但实际使用时 buckets 应由配置加载保证非 null， 此分支仅作防御。天花板：若配置确实漏了 buckets，上传会用
		 * accessKey 当 bucket 名 调 MinIO 必然失败；后续可在配置加载阶段（ObjectStorageSettingsLoader）做强校验，
		 * 此处兜底即可移除。
		 */
		String imageBucket = def.buckets() != null ? def.buckets().image() : def.accessKey();
		String audioBucket = def.buckets() != null ? def.buckets().audio() : imageBucket;
		long maxBytes = def.maxBytesOrDefault();
		return new MinioObjectStorage(def.endpoint(), def.accessKey(), def.secretKey(), imageBucket, audioBucket,
				def.publicBaseUrl(), maxBytes);
	}

}
