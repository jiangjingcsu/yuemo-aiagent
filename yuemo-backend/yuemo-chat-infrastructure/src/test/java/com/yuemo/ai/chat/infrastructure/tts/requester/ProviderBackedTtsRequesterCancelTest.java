package com.yuemo.ai.chat.infrastructure.tts.requester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.session.TtsSegmentRequest;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.gateway.TtsCallback;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequester;
import com.yuemo.ai.chat.domain.port.tts.SessionTtsSynthesisContext;
import com.yuemo.ai.chat.domain.port.tts.TtsAudioConsumer;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisContext;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisRequest;
import com.yuemo.ai.chat.infrastructure.persistence.WorkspaceCwdResolver;
import com.yuemo.ai.chat.infrastructure.tts.registry.TtsProviderRegistry;

/**
 * ProviderBackedTtsRequester 取消功能测试 —— 验证 cancelSegment/cancelAllForAggregate 能中断
 * in-flight 合成，被取消段产出 {@code onAudioFailed}（码 {@code tts_cancelled_by_interrupt}）。
 */
class ProviderBackedTtsRequesterCancelTest {

	@TempDir
	Path tempDir;

	@Test
	void cancelAllForAggregate中断inFlight段并回调onAudioFailed() throws Exception {
		WorkspaceId workspaceId = WorkspaceId.generate();
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(1);
		AtomicReference<ErrorInfo> failedError = new AtomicReference<>();

		// 阻塞 provider：进入 synthesize 即 countDown started，随后长时间 sleep（被取消时抛
		// InterruptedException）
		TtsProvider blockingProvider = new TtsProvider() {
			@Override
			public void synthesize(TtsSynthesisRequest request, String modelKey, TtsAudioConsumer consumer) {
				started.countDown();
				try {
					Thread.sleep(60_000);
					consumer.onComplete();
				}
				catch (InterruptedException e) {
					// 不吞掉：让中断传播到 doSynthesize 外层 catch，被识别为取消分支
					Thread.currentThread().interrupt();
					throw new RuntimeException(e);
				}
			}
		};

		TtsProviderRegistry registry = mock(TtsProviderRegistry.class);
		when(registry.getDefaultProvider()).thenReturn(blockingProvider);
		when(registry.getDefaultModelKey()).thenReturn("test-model");
		when(registry.currentSettings()).thenReturn(null);

		WorkspaceCwdResolver cwdResolver = mock(WorkspaceCwdResolver.class);
		when(cwdResolver.cwdOf(any())).thenReturn(tempDir);

		ProviderBackedTtsRequester requester = new ProviderBackedTtsRequester(registry, cwdResolver);

		SegmentId segmentId = SegmentId.of(0);
		TtsSynthesisContext ctx = new SessionTtsSynthesisContext(workspaceId, SessionId.of("ses_1"), null,
				TurnId.of("turn_1"), StepId.of("step_1"));
		requester.synthesize(new TtsSegmentRequest(segmentId, "你好", ctx), new TtsCallback() {
			@Override
			public void onAudioDelta(SegmentId id, byte[] chunk) {
			}

			@Override
			public void onAudioEnd(SegmentId id, com.yuemo.ai.chat.domain.model.session.TtsSegmentMeta meta) {
				done.countDown();
			}

			@Override
			public void onAudioFailed(SegmentId id, ErrorInfo error) {
				failedError.set(error);
				done.countDown();
			}
		});

		// 等待 provider 进入合成（in-flight 已注册）
		assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();

		// 取消聚合根下所有段
		requester.cancelAllForAggregate("ses_1");

		// 被取消段应闭合为 onAudioFailed，且错误码为取消码
		assertThat(done.await(1, TimeUnit.SECONDS)).isTrue();
		assertThat(failedError.get()).isNotNull();
		assertThat(failedError.get().code()).isEqualTo(TtsRequester.CANCELLED_ERROR_CODE);
	}

}