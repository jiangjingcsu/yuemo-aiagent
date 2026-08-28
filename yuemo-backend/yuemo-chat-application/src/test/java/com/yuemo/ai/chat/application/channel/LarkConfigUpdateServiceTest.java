package com.yuemo.ai.chat.application.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkCredentialVerifier;

/**
 * {@link LarkConfigUpdateService} 飞书配置原子保存用例测试（mock 端口）。
 * <p>
 * 覆盖规则：开启开关 / 启用中变更凭证时，先在锁内用「补丁后凭证」调用 verify 校验凭证，通过才落盘热生效； 校验失败抛
 * {@link BusinessException}(LARK_CREDENTIAL_INVALID) 且不落盘；关开关或仅改非凭证字段时跳过校验。
 * </p>
 */
@DisplayName("LarkConfigUpdateService 飞书配置原子保存用例")
class LarkConfigUpdateServiceTest {

	private final LarkConfigStore configStore = mock(LarkConfigStore.class);

	private final LarkCredentialVerifier credentialVerifier = mock(LarkCredentialVerifier.class);

	/** 构造被测服务（构造器注入两个 mock 端口） */
	private LarkConfigUpdateService newService() {
		return new LarkConfigUpdateService(configStore, credentialVerifier);
	}

	/** 构造指定开关与凭证的飞书配置快照（其余字段用安全默认值） */
	private LarkConfig config(boolean enabled, String appId, String appSecret) {
		return new LarkConfig(enabled, appId, appSecret, List.of(), List.of(), 100L, "");
	}

	@Test
	void 开开关时校验当前凭证并落盘() {
		// given：当前未启用，PATCH 打开开关；verify 返回 ok
		LarkConfig current = config(false, "oldAppId", "oldAppSecret");
		LarkConfig updated = config(true, "oldAppId", "oldAppSecret");
		when(configStore.current()).thenReturn(current);
		when(credentialVerifier.verify("oldAppId", "oldAppSecret")).thenReturn(LarkCredentialVerifier.Result.ok());
		when(configStore.patchAndSave(Map.of("enabled", Boolean.TRUE))).thenReturn(updated);

		// when
		LarkConfig result = newService().patchAndVerify(Map.of("enabled", Boolean.TRUE));

		// then：以 current 凭证校验一次，且返回新快照已启用
		verify(credentialVerifier).verify("oldAppId", "oldAppSecret");
		assertThat(result.enabled()).isTrue();
	}

	@Test
	void 开开关且凭证无效时抛异常且不落盘() {
		// given：当前未启用，PATCH 打开开关；verify 返回 fail
		LarkConfig current = config(false, "oldAppId", "oldAppSecret");
		when(configStore.current()).thenReturn(current);
		when(credentialVerifier.verify("oldAppId", "oldAppSecret"))
			.thenReturn(LarkCredentialVerifier.Result.fail("应用密钥校验失败"));

		// when + then：抛 BusinessException 且 errorCode 为
		// LARK_CREDENTIAL_INVALID，patchAndSave 从未调用
		assertThatThrownBy(() -> newService().patchAndVerify(Map.of("enabled", Boolean.TRUE)))
			.isInstanceOf(BusinessException.class)
			.satisfies(
					e -> assertThat(((BusinessException) e).errorCode()).isEqualTo(AppError.LARK_CREDENTIAL_INVALID));
		verify(configStore, never()).patchAndSave(any());
	}

	@Test
	void 启用中变更凭证时以新凭证校验() {
		// given：当前已启用且为旧凭证，PATCH 写入新凭证；verify 返回 ok
		LarkConfig current = config(true, "oldAppId", "oldAppSecret");
		LarkConfig updated = config(true, "newAppId", "newAppSecret");
		Map<String, Object> patches = Map.of("appId", "newAppId", "appSecret", "newAppSecret");
		when(configStore.current()).thenReturn(current);
		when(credentialVerifier.verify("newAppId", "newAppSecret")).thenReturn(LarkCredentialVerifier.Result.ok());
		when(configStore.patchAndSave(patches)).thenReturn(updated);

		// when
		LarkConfig result = newService().patchAndVerify(patches);

		// then：以新凭证校验一次
		verify(credentialVerifier).verify("newAppId", "newAppSecret");
		assertThat(result.appId()).isEqualTo("newAppId");
	}

	@Test
	void 启用中仅改非凭证字段时跳过校验() {
		// given：当前已启用，PATCH 仅改节流字段
		LarkConfig current = config(true, "oldAppId", "oldAppSecret");
		LarkConfig updated = config(true, "oldAppId", "oldAppSecret");
		when(configStore.current()).thenReturn(current);
		when(configStore.patchAndSave(Map.of("patchThrottleMillis", 100L))).thenReturn(updated);

		// when
		newService().patchAndVerify(Map.of("patchThrottleMillis", 100L));

		// then：verify 从未调用，直接落盘
		verify(credentialVerifier, never()).verify(any(), any());
	}

	@Test
	void 关闭开关时跳过校验且直接落盘() {
		// given：当前已启用，PATCH 关闭开关
		LarkConfig current = config(true, "oldAppId", "oldAppSecret");
		LarkConfig updated = config(false, "oldAppId", "oldAppSecret");
		when(configStore.current()).thenReturn(current);
		when(configStore.patchAndSave(Map.of("enabled", Boolean.FALSE))).thenReturn(updated);

		// when
		LarkConfig result = newService().patchAndVerify(Map.of("enabled", Boolean.FALSE));

		// then：verify 从未调用，直接落盘且未启用
		verify(credentialVerifier, never()).verify(any(), any());
		assertThat(result.enabled()).isFalse();
	}

}
