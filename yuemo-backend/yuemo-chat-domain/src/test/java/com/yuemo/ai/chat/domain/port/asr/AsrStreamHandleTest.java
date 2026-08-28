package com.yuemo.ai.chat.domain.port.asr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

/**
 * AsrStreamHandle 句柄测试 —— 验证 cancel 回调触发与 NO_OP 零副作用。
 */
class AsrStreamHandleTest {

	@Test
	void cancel触发回调() {
		AtomicBoolean cancelled = new AtomicBoolean(false);
		AsrStreamHandle handle = new AsrStreamHandle(() -> cancelled.set(true));
		handle.cancel();
		assertThat(cancelled.get()).isTrue();
	}

	@Test
	void cancel为null抛异常() {
		assertThatThrownBy(() -> new AsrStreamHandle(null)).isInstanceOf(NullPointerException.class);
	}

	@Test
	void NO_OP零副作用() {
		assertThatCode(() -> AsrStreamHandle.NO_OP.cancel()).doesNotThrowAnyException();
	}

}