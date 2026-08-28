package com.yuemo.ai.chat.application.content;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprint;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ReloadableContentSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 内容动态感知引擎（ContentChangeGauge）单元测试。
 *
 * <p>
 * 覆盖核心指纹语义：
 * </p>
 * <ul>
 * <li>开关关闭（默认）→ 引擎 no-op：源不 reload、回调不被调</li>
 * <li>开关开启 + 首次调用 → 建立基准，不触发 reload</li>
 * <li>开关开启 + 指纹变化 → 触发 reload + 回调该源类型</li>
 * <li>指纹未变 → 不触发 reload（惰性零开销核心）</li>
 * </ul>
 *
 * <p>
 * 测试策略：不启动 Spring。mock {@link ReloadableContentSource} 用 {@code @TempDir} 构造目录， 让
 * {@code fingerprint} 读真实文件系统（mtime/大小变化可被感知）；mock {@link BusinessConfigPort} 控制开关。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("内容动态感知引擎（ContentChangeGauge）")
class ContentChangeGaugeTest {

	@TempDir
	Path dir;

	@Mock
	private BusinessConfigPort configPort;

	@Mock
	private ReloadableContentSource source;

	/** 构造 contentSensing.dynamic 开关可控的配置快照。 */
	private BusinessConfigSnapshot snapshot(Boolean dynamic) {
		ChatSettings.ChatSection chat = new ChatSettings.ChatSection(null, null, null, null, null, null, null, null,
				null, null, null, null, new ChatSettings.ContentSensing(dynamic), null);
		return new BusinessConfigSnapshot(chat, null, null, null, null, null, List.of());
	}

	/** 构造一个基于真实 @TempDir 目录的源（资源类型固定 "rule"，fingerprint 指纹目录）。 */
	private ReloadableContentSource dirSource(String type, Path watchDir) {
		return new ReloadableContentSource() {
			@Override
			public String resourceType() {
				return type;
			}

			@Override
			public ContentFingerprint fingerprint(Workspace workspace) {
				return com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprintScanner
					.fingerprint(watchDir);
			}

			@Override
			public void reload() {
				// 测试用空实现（由 Mockito 校验调用）
			}
		};
	}

	@Test
	@DisplayName("开关关闭时引擎 no-op：不 reload、不回调")
	void disabled_switch_noop() {
		when(configPort.current()).thenReturn(snapshot(false));
		ContentChangeGauge gauge = new ContentChangeGauge(List.of(source), configPort);
		AtomicInteger calls = new AtomicInteger();

		gauge.refreshIfChanged(null, type -> calls.incrementAndGet());

		verify(source, org.mockito.Mockito.never()).reload();
		assertThat(calls.get()).isZero();
	}

	@Test
	@DisplayName("开关开启首次调用建立基准，不触发 reload")
	void enabled_first_call_establishes_baseline() {
		when(configPort.current()).thenReturn(snapshot(true));
		when(source.resourceType()).thenReturn("rule");
		when(source.fingerprint(org.mockito.ArgumentMatchers.any())).thenReturn(ContentFingerprint.EMPTY);
		ContentChangeGauge gauge = new ContentChangeGauge(List.of(source), configPort);
		AtomicInteger calls = new AtomicInteger();

		gauge.refreshIfChanged(null, type -> calls.incrementAndGet());

		verify(source, org.mockito.Mockito.never()).reload();
		assertThat(calls.get()).isZero();
	}

	@Test
	@DisplayName("指纹变化触发 reload 并回调变化源（真实文件 mtime/大小感知）")
	void fingerprint_change_triggers_reload() throws Exception {
		when(configPort.current()).thenReturn(snapshot(true));
		Path watch = dir.resolve("watch");
		Files.createDirectories(watch);
		ReloadableContentSource real = dirSource("rule", watch);
		ContentChangeGauge gauge = new ContentChangeGauge(List.of(real), configPort);
		AtomicInteger calls = new AtomicInteger();

		// 首次建立基准
		gauge.refreshIfChanged(null, type -> calls.incrementAndGet());
		assertThat(calls.get()).isZero();

		// 写入新文件 → 指纹变化 → 应触发 reload + 回调
		Files.writeString(watch.resolve("new-rule.md"), "新规则内容");
		gauge.refreshIfChanged(null, type -> calls.incrementAndGet());

		assertThat(calls.get()).isEqualTo(1);
	}

	@Test
	@DisplayName("指纹未变不触发 reload（惰性零开销）")
	void unchanged_fingerprint_no_reload() throws Exception {
		when(configPort.current()).thenReturn(snapshot(true));
		Path watch = dir.resolve("watch2");
		Files.createDirectories(watch);
		Files.writeString(watch.resolve("rule.md"), "内容");
		ReloadableContentSource real = dirSource("rule", watch);
		ContentChangeGauge gauge = new ContentChangeGauge(List.of(real), configPort);
		AtomicInteger calls = new AtomicInteger();

		gauge.refreshIfChanged(null, type -> calls.incrementAndGet());
		gauge.refreshIfChanged(null, type -> calls.incrementAndGet());

		assertThat(calls.get()).isZero();
	}

}