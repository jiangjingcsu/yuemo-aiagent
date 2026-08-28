package com.yuemo.ai.chat.domain.model.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageProviderDefinition.Buckets;

/**
 * {@link ObjectStorageProviderDefinition#maxBytesOrDefault()} 默认值兜底单元测试。
 * <p>
 * 单文件字节上限默认值由领域模型统一解析，{@code ObjectStorageFactory} 不再自行持有默认常量，防止消费方各自 判空导致不一致。
 * </p>
 */
@DisplayName("ObjectStorageProviderDefinition 默认值解析")
class ObjectStorageProviderDefinitionTest {

	@Test
	void maxBytes未配置使用默认值() {
		assertThat(def(null).maxBytesOrDefault()).isEqualTo(5_242_880L);
	}

	@Test
	void maxBytes已配置原样返回() {
		assertThat(def(10_000_000L).maxBytesOrDefault()).isEqualTo(10_000_000L);
	}

	/** 构造测试用 provider 定义（仅关注 maxBytes） */
	private ObjectStorageProviderDefinition def(Long maxBytes) {
		return new ObjectStorageProviderDefinition("minio", "http://localhost:9000", "ak", "sk",
				new Buckets("image", "audio"), null, null, maxBytes);
	}

}
