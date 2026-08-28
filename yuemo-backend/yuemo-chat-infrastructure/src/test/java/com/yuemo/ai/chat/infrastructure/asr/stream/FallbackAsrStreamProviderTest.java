package com.yuemo.ai.chat.infrastructure.asr.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.asr.AsrProvider;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamCallback;

/**
 * FallbackAsrStreamProvider 测试 —— 验证同步 provider 包装为流式回调（一次性 partial + final）。
 */
class FallbackAsrStreamProviderTest {

	@Test
	void 同步provider包装为onPartialThenOnFinal() throws Exception {
		AsrProvider sync = (request, modelKey) -> "识别结果";
		FallbackAsrStreamProvider provider = new FallbackAsrStreamProvider(sync);

		CountDownLatch done = new CountDownLatch(1);
		StringBuilder partials = new StringBuilder();
		AtomicReference<String> finalText = new AtomicReference<>();
		AtomicReference<ErrorInfo> failed = new AtomicReference<>();
		AsrStreamCallback cb = new AsrStreamCallback() {

			@Override
			public void onPartial(String t) {
				partials.append("|").append(t);
			}

			@Override
			public void onFinal(String t) {
				finalText.set(t);
				done.countDown();
			}

			@Override
			public void onFailed(ErrorInfo e) {
				failed.set(e);
				done.countDown();
			}
		};

		provider.transcribe(AsrRequest.ofBase64("AA=="), "m1", cb);
		assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
		assertThat(finalText.get()).isEqualTo("识别结果");
		assertThat(partials.toString()).contains("识别结果");
		assertThat(failed.get()).isNull();
	}

}