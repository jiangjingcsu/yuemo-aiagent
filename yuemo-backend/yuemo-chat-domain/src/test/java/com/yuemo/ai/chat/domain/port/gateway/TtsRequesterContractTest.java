package com.yuemo.ai.chat.domain.port.gateway;

import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;

/**
 * TtsRequester 端口契约测试 —— 验证 NO_OP 与新增 cancel 方法共存且空实现零副作用。
 */
class TtsRequesterContractTest {

	@Test
	void NO_OP支持cancelSegment与cancelAllForAggregate() {
		// 空实现不抛异常即通过（零副作用契约）
		assertThatCode(() -> TtsRequester.NO_OP.cancelSegment(null)).doesNotThrowAnyException();
		assertThatCode(() -> TtsRequester.NO_OP.cancelAllForAggregate(null)).doesNotThrowAnyException();
	}

}