package com.yuemo.ai.chat.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.configuration.AsrSettings;
import com.yuemo.ai.chat.domain.model.configuration.AsrSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingSettings;
import com.yuemo.ai.chat.domain.model.configuration.ModelSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.TtsSettings;
import com.yuemo.ai.chat.domain.model.configuration.TtsSegmentValue;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatSettingsLoader;
import com.yuemo.ai.chat.infrastructure.asr.config.AsrSettingsLoader;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.memory.config.EmbeddingSettingsLoader;
import com.yuemo.ai.chat.infrastructure.tts.config.TtsSettingsLoader;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * ConfigSegment 统一配置读写集成测试。
 * <p>
 * 验证 TTS/ASR/MODEL/EMBEDDING 四种"无 yml 默认值"段在统一进 {@link ConfigSegment} 后的读写正确性：
 * </p>
 * <ul>
 * <li><b>写入前缀</b>：{@code ChatSettingsLoader.patchSegmentAndSave} 按
 * {@link ConfigSegment#settingsPrefix()}
 * 拼接完整路径（TTS→{@code ttsModels.}、ASR→{@code asrModels.}、 MODEL→{@code chatModels.}、
 * EMBEDDING→{@code embeddingModels.}），确保数据落在 settings.json 的正确顶层字段下，而非历史 bug 的顶层散落。</li>
 * <li><b>读取还原</b>：写入后由各专用 Loader（{@code TtsSettingsLoader}/{@code AsrSettingsLoader}/
 * {@code EmbeddingSettingsLoader}）与 {@code ChatSettingsLoader} 读回，验证数据能完整还原（写读一致）。</li>
 * </ul>
 * <p>
 * 为不污染用户真实 {@code ~/.yuemoagent/settings.json}，通过系统属性 {@code yuemoagent.baseDir} 在
 * {@code WorkspaceLayout} 类加载前重定向基础目录到 {@code @TempDir} 临时目录。
 * </p>
 */
@DisplayName("ConfigSegment 统一配置读写（TTS/ASR/MODEL/EMBEDDING）")
class ConfigSegmentReadWriteTest {

	/** 测试用 Jackson 3.x ObjectMapper（与生产 Spring 容器注入的实例行为一致） */
	private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

	@TempDir
	static Path tempDir;

	/** 写盘路径（重定向后的 settings.json） */
	private static Path settingsFile;

	private static ChatSettingsLoader chatSettingsLoader;

	private static TtsSettingsLoader ttsSettingsLoader;

	private static AsrSettingsLoader asrSettingsLoader;

	private static EmbeddingSettingsLoader embeddingSettingsLoader;

	@BeforeAll
	static void redirectBaseDir() {
		// 显式重置 BASE_DIR 到临时目录，避免依赖"类加载前设置系统属性"的时序（该时序在共享 JVM 下会失效导致测试数据污染真实
		// settings.json）
		WorkspaceLayout.resetBaseDirForTest(tempDir);
		settingsFile = WorkspaceLayout.settingsFile();

		// TTS/ASR/MODEL/EMBEDDING 段均无标量元数据（hasMetadata=false），validateSegment 直接跳过，
		// 故 metadataProvider 用 mock 即可（不会被调用）。
		ChatSettingsMetadataProvider metadataProvider = mock(ChatSettingsMetadataProvider.class);
		chatSettingsLoader = new ChatSettingsLoader(OBJECT_MAPPER, metadataProvider);
		ttsSettingsLoader = new TtsSettingsLoader(OBJECT_MAPPER);
		asrSettingsLoader = new AsrSettingsLoader(OBJECT_MAPPER);
		embeddingSettingsLoader = new EmbeddingSettingsLoader(OBJECT_MAPPER);
		// 确保各测试从空文件开始
		ensureEmptySettings();
	}

	/** 删除已存在的 settings.json，保证每个测试类从干净状态开始 */
	private static void ensureEmptySettings() {
		try {
			Files.deleteIfExists(settingsFile);
		}
		catch (IOException e) {
			throw new IllegalStateException("清理测试 settings.json 失败", e);
		}
	}

	@Test
	@DisplayName("TTS 段：写入落在 ttsModels 顶层字段，TtsSettingsLoader 能完整读回")
	void should_write_tts_under_ttsModels_prefix_and_read_back() {
		// 构造 TTS 段补丁（相对段根路径）
		Map<String, Object> model = Map.of("displayName", "龙安欢", "params",
				Map.of("model", "qwen-audio-3.0-tts-flash", "voice", "longanhuan_v3.6"));
		Map<String, Object> dashscope = Map.of("type", "dashscope", "baseUrl", "https://example.com/tts", "apiKey",
				"sk-test", "models", Map.of("qwen-audio-3.0-tts-flash", model));

		Map<String, Object> patches = new HashMap<>();
		patches.put("bufferSizeChars", 120);
		patches.put("maxConcurrentSynthesis", 50);
		patches.put("defaultModel", Map.of("provider", "dashscope", "model", "qwen-audio-3.0-tts-flash"));
		patches.put("providers.dashscope", dashscope);

		chatSettingsLoader.patchSegmentAndSave(ConfigSegment.TTS, patches);

		// 1. 写入路径：settings.json 顶层含 ttsModels，且不含顶层 tts、不含全局 enabled
		JsonNode root = readSettingsRoot();
		assertThat(root.has("ttsModels")).as("TTS 段应写入 ttsModels 顶层字段").isTrue();
		assertThat(root.has("tts")).as("不应残留顶层 tts 字段").isFalse();
		assertThat(root.at("/ttsModels").has("enabled")).as("TTS 段不应含全局 enabled 字段").isFalse();
		assertThat(root.at("/ttsModels/bufferSizeChars").asInt()).isEqualTo(120);
		assertThat(root.at("/ttsModels/maxConcurrentSynthesis").asInt()).isEqualTo(50);
		assertThat(root.at("/ttsModels/providers/dashscope/type").asString()).isEqualTo("dashscope");

		// 2. 读取还原：TtsSettingsLoader.load() 能反序列化
		TtsSettings settings = ttsSettingsLoader.load();
		assertThat(settings.bufferSizeChars()).isEqualTo(120);
		assertThat(settings.maxConcurrentSynthesis()).isEqualTo(50);
		assertThat(settings.defaultModel().provider()).isEqualTo("dashscope");
		assertThat(settings.providers()).containsKey("dashscope");

		// 3. 段值投影一致
		TtsSegmentValue segmentValue = TtsSegmentValue.from(settings);
		assertThat(segmentValue.providers().get("dashscope").baseUrl()).isEqualTo("https://example.com/tts");
		assertThat(segmentValue.maxConcurrentSynthesis()).isEqualTo(50);
	}

	@Test
	@DisplayName("ASR 段：写入落在 asrModels 顶层字段，AsrSettingsLoader 能完整读回")
	void should_write_asr_under_asrModels_prefix_and_read_back() {
		Map<String, Object> model = Map.of("displayName", "录音模型", "params", Map.of("model", "qwen-asr-3.0"));
		Map<String, Object> dashscope = Map.of("type", "dashscope", "baseUrl", "https://example.com/asr", "apiKey",
				"sk-test", "models", Map.of("qwen-asr-3.0", model));

		Map<String, Object> patches = new HashMap<>();
		patches.put("defaultModel", Map.of("provider", "dashscope", "model", "qwen-asr-3.0"));
		patches.put("providers.dashscope", dashscope);

		chatSettingsLoader.patchSegmentAndSave(ConfigSegment.ASR, patches);

		// 1. 写入路径：settings.json 顶层含 asrModels，且不含顶层 asr、不含全局 enabled
		JsonNode root = readSettingsRoot();
		assertThat(root.has("asrModels")).as("ASR 段应写入 asrModels 顶层字段").isTrue();
		assertThat(root.has("asr")).as("不应残留顶层 asr 字段").isFalse();
		assertThat(root.at("/asrModels").has("enabled")).as("ASR 段不应含全局 enabled 字段").isFalse();
		assertThat(root.at("/asrModels/providers/dashscope/type").asString()).isEqualTo("dashscope");

		// 2. 读取还原
		AsrSettings settings = asrSettingsLoader.load();
		assertThat(settings.defaultModel().provider()).isEqualTo("dashscope");
		assertThat(settings.providers()).containsKey("dashscope");

		// 3. 段值投影一致
		AsrSegmentValue segmentValue = AsrSegmentValue.from(settings);
		assertThat(segmentValue.providers().get("dashscope").baseUrl()).isEqualTo("https://example.com/asr");
	}

	@Test
	@DisplayName("EMBEDDING 段：写入落在 embeddingModels 顶层字段，EmbeddingSettingsLoader 能完整读回")
	void should_write_embedding_under_embeddingModels_prefix_and_read_back() {
		Map<String, Object> model = Map.of("displayName", "文本嵌入 v4", "params",
				Map.of("model", "text-embedding-v4", "dimensions", 1024));
		Map<String, Object> aliyun = Map.of("type", "openai", "baseUrl",
				"https://dashscope.aliyuncs.com/compatible-mode/v1", "apiKey", "sk-test", "models",
				Map.of("text-embedding-v4", model));

		Map<String, Object> patches = new HashMap<>();
		patches.put("providers.aliyun", aliyun);

		chatSettingsLoader.patchSegmentAndSave(ConfigSegment.EMBEDDING, patches);

		// 1. 写入路径：settings.json 顶层含 embeddingModels，数据落在 embeddingModels 下（无
		// defaultModel）
		JsonNode root = readSettingsRoot();
		assertThat(root.has("embeddingModels")).as("EMBEDDING 段应写入 embeddingModels 顶层字段").isTrue();
		assertThat(root.at("/embeddingModels").has("defaultModel")).as("EMBEDDING 段不应含 defaultModel（去默认化）").isFalse();
		assertThat(root.at("/embeddingModels/providers/aliyun/type").asString()).isEqualTo("openai");
		assertThat(root.at("/embeddingModels/providers/aliyun/models/text-embedding-v4/params/dimensions").asInt())
			.isEqualTo(1024);

		// 2. 读取还原：EmbeddingSettingsLoader.load() 能反序列化
		EmbeddingSettings settings = embeddingSettingsLoader.load();
		assertThat(settings.providers()).containsKey("aliyun");
		assertThat(settings.providers().get("aliyun").baseUrl())
			.isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1");

		// 3. 段值投影一致
		EmbeddingSegmentValue segmentValue = EmbeddingSegmentValue.from(settings);
		assertThat(segmentValue.providers().get("aliyun").models()).containsKey("text-embedding-v4");
	}

	@Test
	@DisplayName("MODEL 段：写入落在 chatModels 顶层字段（修复历史 chatmodel 散落 bug）")
	void should_write_model_under_chatModels_prefix() {
		Map<String, Object> model = Map.of("model", "agnes-2.5-flash", "displayName", "agnes-2.5-flash", "temperature",
				0, "multimodal", true);

		Map<String, Object> patches = new HashMap<>();
		patches.put("defaultModel", Map.of("provider", "agnes", "model", "agnes-2.5-flash"));
		patches.put("providers.agnes", Map.of("baseUrl", "https://api.example.com/v1", "apiKey", "sk-test", "apiFormat",
				"openai", "models", java.util.List.of(model)));

		chatSettingsLoader.patchSegmentAndSave(ConfigSegment.MODEL, patches);

		// 修复后：MODEL 段 settingsPrefix 从 "" 改为 "chatModels."，数据必须落在 chatModels 下
		JsonNode root = readSettingsRoot();
		assertThat(root.has("chatModels")).as("MODEL 段应写入 chatModels 顶层字段").isTrue();
		assertThat(root.at("/chatModels/defaultModel/provider").asString()).isEqualTo("agnes");
		assertThat(root.at("/chatModels/providers/agnes/apiFormat").asString()).isEqualTo("openai");

		// 读回 ChatSettings 验证
		ChatSettings settings = chatSettingsLoader.load();
		assertThat(settings.chatModels()).isNotNull();
		assertThat(settings.chatModels().defaultModel().provider()).isEqualTo("agnes");
		assertThat(settings.chatModels().providers()).containsKey("agnes");
	}

	@Test
	@DisplayName("MODEL 段：空 models 的 Provider 可落盘（前端先建 Provider 后加模型的两步交互）")
	void should_allow_provider_with_empty_models() {
		// 复现 AddProviderDialog 首次配置场景：Provider 先建、模型后加，models 为空列表
		Map<String, Object> patches = new HashMap<>();
		patches.put("providers.agnes", Map.of("baseUrl", "https://api.example.com/v1", "apiKey", "sk-test", "apiFormat",
				"openai", "models", java.util.List.of()));

		// 修复前此处抛 "models 不能为空"；修复后应正常落盘且可读回
		chatSettingsLoader.patchSegmentAndSave(ConfigSegment.MODEL, patches);

		JsonNode root = readSettingsRoot();
		assertThat(root.at("/chatModels/providers/agnes/models")).isEmpty();
		ChatSettings settings = chatSettingsLoader.load();
		assertThat(settings.chatModels().providers().get("agnes").models()).isEmpty();
	}

	@Test
	@DisplayName("TTS/ASR/MODEL 三段同写：互不覆盖，各落在各自顶层字段")
	void should_keep_three_segments_isolated() {
		// TTS
		Map<String, Object> ttsPatches = new HashMap<>();
		ttsPatches.put("enabled", true);
		ttsPatches.put("bufferSizeChars", 100);
		ttsPatches.put("providers.dashscope", Map.of("type", "dashscope", "baseUrl", "https://tts.example.com",
				"apiKey", "sk-tts", "models", Map.of()));
		chatSettingsLoader.patchSegmentAndSave(ConfigSegment.TTS, ttsPatches);

		// ASR
		Map<String, Object> asrPatches = new HashMap<>();
		asrPatches.put("enabled", false);
		asrPatches.put("providers.dashscope", Map.of("type", "dashscope", "baseUrl", "https://asr.example.com",
				"apiKey", "sk-asr", "models", Map.of()));
		chatSettingsLoader.patchSegmentAndSave(ConfigSegment.ASR, asrPatches);

		// MODEL
		Map<String, Object> modelPatches = new HashMap<>();
		modelPatches.put("defaultModel", Map.of("provider", "agnes", "model", "agnes-2.5-flash"));
		chatSettingsLoader.patchSegmentAndSave(ConfigSegment.MODEL, modelPatches);

		JsonNode root = readSettingsRoot();
		assertThat(root.at("/ttsModels/enabled").asBoolean()).isTrue();
		assertThat(root.at("/asrModels/enabled").asBoolean()).isFalse();
		assertThat(root.at("/chatModels/defaultModel/provider").asString()).isEqualTo("agnes");

		// 三段独立读回，互不污染
		assertThat(ttsSettingsLoader.load().providers().get("dashscope").baseUrl())
			.isEqualTo("https://tts.example.com");
		assertThat(asrSettingsLoader.load().providers().get("dashscope").baseUrl())
			.isEqualTo("https://asr.example.com");
		assertThat(chatSettingsLoader.load().chatModels().defaultModel().provider()).isEqualTo("agnes");
	}

	@Test
	@DisplayName("保序：反序列化后 provider/models 顺序 = settings.json 文件顺序（修复 Map.copyOf 洗牌 bug）")
	void should_preserve_provider_insertion_order_after_deserialization() {
		// 复用实测会触发 Map.copyOf 洗牌的 key 组合（deepseek/agnes/ollama/volcano）
		String json = """
				{
					"chatModels": {
						"defaultModel": { "provider": "deepseek", "model": "deepseek-chat" },
						"providers": {
							"deepseek": { "baseUrl": "https://api.deepseek.com/v1", "apiKey": "sk-test", "apiFormat": "openai", "models": [] },
							"agnes": { "baseUrl": "https://api.agnes.com/v1", "apiKey": "sk-test", "apiFormat": "openai", "models": [] },
							"ollama": { "baseUrl": "http://localhost:11434", "apiFormat": "ollama", "models": [] },
							"volcano": { "baseUrl": "https://api.volcano.com/v1", "apiKey": "sk-test", "apiFormat": "openai", "models": [] }
						}
					}
				}
				""";
		// 直接写固定顺序的 settings.json，绕过 PATCH（patches 用 HashMap 无法保证顺序，反而不符合"文件顺序"语义）
		ensureEmptySettings();
		try {
			Files.writeString(settingsFile, json);
		}
		catch (IOException e) {
			throw new IllegalStateException("写入测试 settings.json 失败", e);
		}

		// 清缓存后读盘：ChatSettings 保序
		chatSettingsLoader.reload();
		ChatSettings settings = chatSettingsLoader.load();
		assertThat(settings.chatModels().providers().keySet().stream().toList())
			.as("反序列化后 provider 顺序应保留文件顺序（Map.copyOf 会洗牌）")
			.containsExactly("deepseek", "agnes", "ollama", "volcano");

		// GET /api/config/model 的段投影同样保序
		ModelSegmentValue segmentValue = ModelSegmentValue.from(settings);
		assertThat(segmentValue.providers().keySet().stream().toList()).as("段投影后 provider 顺序应保留文件顺序")
			.containsExactly("deepseek", "agnes", "ollama", "volcano");
	}

	/** 读取测试 settings.json 为 JSON 树 */
	private static JsonNode readSettingsRoot() {
		try {
			return OBJECT_MAPPER.readTree(Files.readString(settingsFile));
		}
		catch (IOException e) {
			throw new IllegalStateException("读取测试 settings.json 失败: " + settingsFile, e);
		}
	}

}