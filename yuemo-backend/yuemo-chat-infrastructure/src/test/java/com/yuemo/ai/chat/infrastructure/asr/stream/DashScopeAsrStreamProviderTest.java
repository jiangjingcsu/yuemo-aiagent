package com.yuemo.ai.chat.infrastructure.asr.stream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamCallback;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.domain.model.storage.StorageCategory;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;

/**
 * DashScopeAsrStreamProvider 同步校验路径测试。
 * <p>
 * 只验证无需 WebSocket 的失败路径（未配置 apiKey / 模型不存在），这两条在启动流式转写前即抛
 * {@link IllegalStateException}。流式回调语义（partial/final/failed）依赖真实 WebSocket 链路，
 * 不在纯单元环境覆盖，由阶段 4 端到端联调验证。
 * </p>
 */
class DashScopeAsrStreamProviderTest {

	/** 永不触发的存储桩（失败路径不消费音频字节）。 */
	private static final ObjectStoragePort STORAGE = new ObjectStoragePort() {

		@Override
		public StorageRef upload(byte[] bytes, String filename, StorageCategory category) {
			throw new UnsupportedOperationException("测试桩不执行上传");
		}

		@Override
		public byte[] loadBytes(StorageRef ref) {
			throw new UnsupportedOperationException("测试桩不执行 loadBytes");
		}

		@Override
		public StorageRef resolveRef(String publicUrl) {
			throw new UnsupportedOperationException("测试桩不执行 resolveRef");
		}

		@Override
		public boolean isConfigured() {
			return true;
		}
	};

	/** 无操作回调桩（失败路径不会触发回调）。 */
	private static final AsrStreamCallback CALLBACK = new AsrStreamCallback() {

		@Override
		public void onPartial(String partialText) {
		}

		@Override
		public void onFinal(String finalText) {
		}

		@Override
		public void onFailed(com.yuemo.ai.chat.domain.model.shared.ErrorInfo error) {
		}
	};

	@Test
	void 未配置apiKey时抛异常() {
		AsrProviderDefinition def = new AsrProviderDefinition("dashscope", null, null, Map.of(), Map.of());
		DashScopeAsrStreamProvider provider = new DashScopeAsrStreamProvider(def, STORAGE);
		assertThatThrownBy(() -> provider.transcribe(AsrRequest.ofBase64("AA=="), "m1", CALLBACK))
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void 模型不存在时抛异常() {
		AsrProviderDefinition def = new AsrProviderDefinition("dashscope", null, "key", Map.of(), Map.of());
		DashScopeAsrStreamProvider provider = new DashScopeAsrStreamProvider(def, STORAGE);
		assertThatThrownBy(() -> provider.transcribe(AsrRequest.ofBase64("AA=="), "m1", CALLBACK))
			.isInstanceOf(IllegalStateException.class);
	}

}