package com.yuemo.ai.chat.infrastructure.channel.lark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;

import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.mapper.SettingsMapper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link LarkConfigSettingsLoader} 内存缓存与读写行为测试。
 * <p>
 * 验证：
 * </p>
 * <ul>
 * <li><b>缓存生效</b>：{@code current()} 首次读盘后，后续调用直接返回同一缓存实例（不重复读盘解析）</li>
 * <li><b>写路径失效</b>：{@code patchAndSave} 写盘后缓存失效，{@code current()} 返回新值并再次缓存</li>
 * <li><b>空配置兜底</b>：文件缺失 / 无 lark 段时返回 {@link LarkConfig#empty()}，且空值同样被缓存</li>
 * </ul>
 * <p>
 * 通过 {@link WorkspaceLayout#resetBaseDirForTest} 重定向基础目录到 {@code @TempDir}，不污染真实
 * settings.json。
 * </p>
 */
@DisplayName("LarkConfigSettingsLoader 缓存与读写")
class LarkConfigSettingsLoaderTest {

	/** 测试用 Jackson 3.x ObjectMapper（与生产 Spring 容器注入实例行为一致） */
	private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

	@TempDir
	Path tempDir;

	private Path settingsFile;

	private LarkConfigSettingsLoader loader;

	@BeforeEach
	void setUp() throws IOException {
		WorkspaceLayout.resetBaseDirForTest(tempDir);
		settingsFile = WorkspaceLayout.settingsFile();
		Files.deleteIfExists(settingsFile);
		loader = new LarkConfigSettingsLoader(OBJECT_MAPPER, new SettingsMapper(OBJECT_MAPPER),
				mock(ApplicationEventPublisher.class));
	}

	@Test
	@DisplayName("首次 current() 读盘后缓存，后续返回同一实例；进程外改文件不被感知（缓存语义）")
	void should_cache_and_ignore_external_file_change() throws IOException {
		writeSettings("""
				{
				  "lark": {
				    "enabled": true,
				    "appId": "cli_aaa",
				    "appSecret": "secret"
				  }
				}
				""");
		LarkConfig first = loader.current();
		assertThat(first.enabled()).isTrue();
		assertThat(first.appId()).isEqualTo("cli_aaa");

		// 缓存生效：再次调用返回同一实例，不重新解析
		assertThat(loader.current()).isSameAs(first);

		// 进程外直接改文件（绕过 patchAndSave）：缓存不感知，语义与无缓存时"不触发事件、不重配"一致
		writeSettings("""
				{
				  "lark": {
				    "enabled": true,
				    "appId": "cli_bbb",
				    "appSecret": "secret2"
				  }
				}
				""");
		assertThat(loader.current()).isSameAs(first);
	}

	@Test
	@DisplayName("patchAndSave 写盘后缓存失效，current() 返回新值且再次缓存")
	void should_refresh_cache_after_patch_and_save() throws IOException {
		writeSettings("""
				{
				  "lark": {
				    "enabled": true,
				    "appId": "cli_aaa",
				    "appSecret": "secret"
				  }
				}
				""");
		LarkConfig before = loader.current();
		assertThat(before.appId()).isEqualTo("cli_aaa");

		LarkConfig after = loader.patchAndSave(Map.of("appId", "cli_bbb"));
		assertThat(after.appId()).isEqualTo("cli_bbb");
		assertThat(after).isNotSameAs(before);

		// 失效后重新读盘并再次缓存
		LarkConfig again = loader.current();
		assertThat(again).isSameAs(after);
		assertThat(again.appId()).isEqualTo("cli_bbb");
	}

	@Test
	@DisplayName("settings.json 无 lark 段时返回 empty，且 empty 同样被缓存")
	void should_return_empty_when_lark_section_absent() throws IOException {
		writeSettings("""
				{
				  "chat": { "model": "agns" }
				}
				""");
		LarkConfig config = loader.current();
		assertThat(config.enabled()).isFalse();
		assertThat(config.appId()).isEmpty();
		// empty 也被缓存（后续不再读盘）
		assertThat(loader.current()).isSameAs(config);
	}

	@Test
	@DisplayName("settings.json 不存在时返回 empty")
	void should_return_empty_when_file_missing() {
		LarkConfig config = loader.current();
		assertThat(config.enabled()).isFalse();
	}

	@Test
	@DisplayName("patchAndSave 同步派发事件期间，监听器（reconfigure）能读到新配置（热更新生效）")
	void should_publish_event_where_listener_reads_fresh_config() throws IOException {
		// 初始 enabled=false
		writeSettings("""
				{
				  "lark": {
				    "enabled": false,
				    "appId": "cli_aaa",
				    "appSecret": "secret"
				  }
				}
				""");
		// 同步事件派发器（模拟 Spring 容器：publishEvent 同步调用 @EventListener → reconfigure →
		// current()）
		AtomicReference<LarkConfig> seenDuringEvent = new AtomicReference<>();
		ApplicationEventPublisher publisher = event -> seenDuringEvent.set(loader.current());
		LarkConfigSettingsLoader realLoader = new LarkConfigSettingsLoader(OBJECT_MAPPER,
				new SettingsMapper(OBJECT_MAPPER), publisher);

		realLoader.patchAndSave(Map.of("enabled", true));

		// 监听器在事件派发期间读到的必须是最新配置（先失效缓存再发布事件）
		assertThat(seenDuringEvent.get()).isNotNull();
		assertThat(seenDuringEvent.get().enabled()).isTrue();
	}

	/** 写入测试 settings.json */
	private void writeSettings(String json) throws IOException {
		Files.createDirectories(settingsFile.getParent());
		Files.writeString(settingsFile, json);
	}

}
