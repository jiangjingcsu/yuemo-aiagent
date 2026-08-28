package com.yuemo.ai.chat.laboratory.cache;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * DeepSeek V4 Flash 上下文缓存命中探测脚本。
 *
 * <p>
 * <b>目的</b>：验证「记忆消息固定放到 message 末尾」时，per-turn 不变的固定记忆消息是否每轮都被重新计算 （缓存未命中），还是只需计算新增的
 * usermessage。判定依据是 DeepSeek 响应 usage 里的 {@code prompt_cache_hit_tokens} 与
 * {@code prompt_cache_miss_tokens}：前缀逐 token 一致的部分计入 hit， 变化/新增部分计入 miss。
 * </p>
 *
 * <p>
 * <b>测试步骤</b>（system / tools / 记忆全部固定，仅逐步新增一条不同的 usermessage）：
 * </p>
 *
 * <pre>
 * 第 1 轮：[S, M]              （固定基线，先建立缓存）
 * 第 2 轮：[S, U1, M]          （新增 usermessage1）
 * 第 3 轮：[S, U1, U2, M]      （再新增 usermessage2）
 * 第 4 轮：[S, U1, U2, U3, M]  （再新增 usermessage3）
 * ...（依此类推，记忆 M 恒在消息流末尾）
 * </pre>
 *
 * <p>
 * <b>核心观察</b>：对比第 N 轮的 cache_hit 与第 N-1 轮的 prompt_tokens。
 * </p>
 * <ul>
 * <li>若记忆处在缓存前缀内：第 N 轮应命中第 N-1 轮的全部输入（hit ≈ 上轮 prompt_tokens）；</li>
 * <li>若记忆因「位置随历史后移」而不在公共前缀内：每轮 cache_hit 都比上轮 prompt_tokens 少约一个
 * 记忆规模，即记忆每轮都被全价重算，cache_miss = 新增 usermessage + 记忆。</li>
 * </ul>
 *
 * <p>
 * <b>运行</b>：API key 通过环境变量 {@code DEEPSEEK_API_KEY} 传入（可用 args[0] 覆盖），非流式请求。
 * </p>
 */
public final class DeepSeekCacheProbe {

	/** DeepSeek 官方 Chat Completions 端点 */
	private static final String BASE_URL = "https://api.deepseek.com/chat/completions";

	/** 被测模型 */
	private static final String MODEL = "deepseek-v4-flash";

	/** 对话轮数（含第 1 轮固定基线） */
	private static final int ROUNDS = 5;

	/** 生成回复的最大输出 token（测试只关心 usage，回复长短无影响） */
	private static final int MAX_TOKENS = 64;

	/** 请求/响应超时（秒） */
	private static final long TIMEOUT_SECONDS = 180;

	/** 轮间请求间隔（毫秒）：排除「上一轮缓存尚未 commit 就被下一轮赶上」的 timing 因素 */
	private static final long ROUND_DELAY_MS = 2000;

	/** JSON 媒体类型 */
	private static final String JSON = "application/json; charset=utf-8";

	private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

	/** 固定的 system 消息：模拟真实项目上下文（稳定、较长） */
	private static final String SYSTEM_TEXT = """
			你是 Yuemo，一款集成在桌面 IDE 中的 AI 编程助手，遵循用户当前工作区的项目约定完成编码任务。
			【当前项目】yuemo-aiagent6.0 —— 一个基于 Spring AI 的 AI Agent 项目，采用 DDD 分层架构。
			【编码规范】
			1. 所有代码注释、文档、提示词必须使用中文。
			2. Java 值对象优先使用 record（Java 21）。
			3. 禁止硬编码，配置项必须提取到配置文件或常量类。
			4. 禁止在代码中使用全限定类名，必须通过 import 简化。
			5. 第三方依赖版本统一在父 pom 的 dependencyManagement 中声明，子模块不写版本号。
			6. 项目统一使用 Jackson 3.x（tools.jackson.databind.ObjectMapper）。
			【工作流程】
			1. 修改代码前先阅读相关文件，理解现有实现后再动手。
			2. 遵循目标驱动执行：先定义成功标准，再通过测试验证。
			3. 简单任务优先，避免过度设计，不做用户没有要求的功能。
			【输出要求】
			1. 回答简洁直接，先说结论再给依据。
			2. 涉及代码引用时给出可点击的文件链接。
			3. 不确定的地方先向用户确认，不擅自假设。
			""";

	/** 固定的记忆消息：per-turn 不变的固定上下文，模拟记忆注入，恒定放在消息流末尾 */
	private static final String MEMORY_TEXT = """
			【记忆档案】（per-turn 不变的固定上下文）
			用户长期目标：构建一个可复盘、可教学的中文 AI Agent 工程，代码质量优先于速度。
			用户偏好：中文沟通、DDD 分层、record 优先、配置不硬编码、修改代码前先咨询并逐个确认。
			项目约定：后端运行在虚拟线程池，禁止 synchronized，互斥统一使用 ReentrantLock。
			技术栈：Spring AI 2.x + Spring Boot 4.x + Jackson 3.x + Reactor + Electron 桌面前端。
			""";

	/** 每轮新增的 user 消息（内容各不相同，模拟真实提问） */
	private static final List<String> USER_TEXTS = List.of("帮我分析当前项目的模块划分，并给出各模块的职责说明。", "我想给后端新增一个统计接口，应该放在哪个模块？",
			"项目里 record 和 Lombok @Data 的使用边界是什么？", "如何验证修改代码后没有破坏现有功能？", "请帮我设计一段用于测试 KV 缓存命中率的中文注释。");

	private final HttpClient httpClient;

	private final String apiKey;

	/**
	 * 单次调用返回的 token 用量（完整数字，不做百分比换算）。
	 */
	private record Usage(int promptTokens, int cacheHit, int cacheMiss, int totalTokens) {
	}

	public DeepSeekCacheProbe(String apiKey) {
		this.apiKey = apiKey;
		this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(TIMEOUT_SECONDS)).build();
	}

	public static void main(String[] args) throws Exception {
		String apiKey = System.getenv("DEEPSEEK_API_KEY");
		if (args.length > 0 && !args[0].isBlank()) {
			apiKey = args[0];
		}
		if (apiKey == null || apiKey.isBlank()) {
			throw new IllegalArgumentException("缺少 DeepSeek API Key：请设置环境变量 DEEPSEEK_API_KEY 或用命令行参数传入");
		}
		new DeepSeekCacheProbe(apiKey).run();
	}

	/** 主流程：逐轮递增请求（轮间加间隔），打印完整 token 数据，最后跑决定性对照实验 */
	private void run() throws Exception {
		System.out
			.println("========== 实验 1：记忆固定放 message 末尾，逐步新增 usermessage（轮间间隔 " + ROUND_DELAY_MS + "ms） ==========");
		printHeader();
		List<Usage> usages = new ArrayList<>();
		for (int round = 1; round <= ROUNDS; round++) {
			List<Map<String, Object>> messages = buildMessages(round);
			Usage usage = call(messages);
			usages.add(usage);
			printRound(round, usage);
			Thread.sleep(ROUND_DELAY_MS);
		}
		System.out.println();
		printAnalysis(usages);

		// 决定性对照：把同一个请求原样连发两次（内容完全一致，仅间隔 ROUND_DELAY_MS）
		// 若第 2 次几乎全命中，说明缓存对「完全相同内容」生效，则原实验中 U2 未命中只能归因于
		// 「内容变化导致的块级失效」，与发送间隔无关。
		System.out.println();
		System.out.println("========== 实验 2：完全相同请求连发两次（隔离 timing 与块级缓存） ==========");
		printHeader();
		List<Map<String, Object>> same = buildMessages(4);
		List<Usage> replay = new ArrayList<>();
		for (int i = 1; i <= 2; i++) {
			Usage usage = call(same);
			replay.add(usage);
			printRound(i, usage);
			Thread.sleep(ROUND_DELAY_MS);
		}
		System.out.println();
		System.out.println(">> 对照判据：第 2 次 cache_hit ≈ 第 1 次 prompt_tokens（期望 " + replay.get(0).promptTokens() + "）。");
		System.out.println(">> 若成立 → 缓存对完全相同内容生效，U2 未命中是块级缓存（内容变化）所致，与发送间隔无关；");
		System.out.println(">> 若不成立 → 存在 timing/缓存未生效因素，需进一步排查。");
	}

	/**
	 * 构造第 round 轮的消息序列。
	 * <p>
	 * 结构：{@code [S] + U1..U(round-1) + M}。第 1 轮为纯固定基线 {@code [S, M]}， 从第 2
	 * 轮起每轮在记忆前新增一条不同的 usermessage，记忆 M 恒在消息流末尾。
	 * </p>
	 */
	private List<Map<String, Object>> buildMessages(int round) {
		List<Map<String, Object>> messages = new ArrayList<>();
		messages.add(message("system", SYSTEM_TEXT));
		for (int i = 1; i <= round - 1; i++) {
			messages.add(message("user", USER_TEXTS.get(i - 1)));
		}
		messages.add(message("user", MEMORY_TEXT));
		return messages;
	}

	/** 构造单条消息 */
	private Map<String, Object> message(String role, String content) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("role", role);
		m.put("content", content);
		return m;
	}

	/** 调用一次 Chat Completions，解析 usage（完整数字） */
	private Usage call(List<Map<String, Object>> messages) throws Exception {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("model", MODEL);
		body.put("messages", messages);
		body.put("max_tokens", MAX_TOKENS);
		body.put("stream", false);
		body.put("tools", buildTools());

		String requestJson = OBJECT_MAPPER.writeValueAsString(body);
		HttpRequest request = HttpRequest.newBuilder()
			.uri(URI.create(BASE_URL))
			.header("Authorization", "Bearer " + apiKey)
			.header("Content-Type", JSON)
			.timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
			.POST(HttpRequest.BodyPublishers.ofString(requestJson))
			.build();

		HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
		if (response.statusCode() / 100 != 2) {
			throw new IllegalStateException("DeepSeek API 返回 " + response.statusCode() + "：" + response.body());
		}
		return parseUsage(response.body());
	}

	/** 解析 usage 中的缓存命中/未命中 token（完整数字） */
	private Usage parseUsage(String responseJson) throws Exception {
		JsonNode root = OBJECT_MAPPER.readTree(responseJson);
		JsonNode usage = root.path("usage");
		int promptTokens = usage.path("prompt_tokens").asInt(0);
		int cacheHit = usage.path("prompt_cache_hit_tokens").asInt(0);
		if (cacheHit == 0) {
			// 回退字段：部分供应商只上报 prompt_tokens_details.cached_tokens
			cacheHit = usage.path("prompt_tokens_details").path("cached_tokens").asInt(0);
		}
		int cacheMiss = usage.path("prompt_cache_miss_tokens").asInt(promptTokens - cacheHit);
		int totalTokens = usage.path("total_tokens").asInt(promptTokens);
		return new Usage(promptTokens, cacheHit, cacheMiss, totalTokens);
	}

	/** 固定的工具定义（与消息无关，仅用于模拟真实请求携带 tools） */
	private List<Map<String, Object>> buildTools() {
		return List.of(
				functionTool("get_weather", "查询指定城市的实时天气",
						Map.of("city", Map.of("type", "string", "description", "城市名"))),
				functionTool("search_web", "搜索互联网获取最新信息",
						Map.of("query", Map.of("type", "string", "description", "搜索关键词"))));
	}

	private Map<String, Object> functionTool(String name, String description, Map<String, Object> properties) {
		Map<String, Object> parameters = new LinkedHashMap<>();
		parameters.put("type", "object");
		parameters.put("properties", properties);
		parameters.put("required", List.of(properties.keySet().iterator().next()));

		Map<String, Object> function = new LinkedHashMap<>();
		function.put("name", name);
		function.put("description", description);
		function.put("parameters", parameters);

		Map<String, Object> tool = new LinkedHashMap<>();
		tool.put("type", "function");
		tool.put("function", function);
		return tool;
	}

	private void printHeader() {
		System.out.printf("%-8s %-16s %-16s %-16s %-14s%n", "轮次", "prompt_tokens", "cache_hit_tokens",
				"cache_miss_tokens", "total_tokens");
	}

	private void printRound(int round, Usage usage) {
		System.out.printf("%-8d %-16d %-16d %-16d %-14d%n", round, usage.promptTokens(), usage.cacheHit(),
				usage.cacheMiss(), usage.totalTokens());
	}

	/**
	 * 打印逐轮增量对比与结论。
	 * <p>
	 * 关键判据：第 N 轮（N≥2）的 cache_hit 与第 N-1 轮的 prompt_tokens 之差。 若记忆在缓存前缀内，则第 N 轮应命中第 N-1
	 * 轮全部输入（差值为 0）； 若记忆因位置后移而未命中，则差值 ≈ 记忆规模，说明记忆每轮全价重算。
	 * </p>
	 */
	private void printAnalysis(List<Usage> usages) {
		System.out.println("========== 逐轮对比（完整 token 数据） ==========");
		System.out.printf("%-8s %-20s %-20s %-24s%n", "轮次", "上轮 prompt_tokens", "本轮 cache_hit", "差(hit-上轮prompt)");
		for (int i = 1; i < usages.size(); i++) {
			Usage prev = usages.get(i - 1);
			Usage cur = usages.get(i);
			int diff = cur.cacheHit() - prev.promptTokens();
			System.out.printf("%-8d %-20d %-20d %-24d%n", i + 1, prev.promptTokens(), cur.cacheHit(), diff);
		}

		// 量化：从第 2 轮起，每轮 cache_miss 都包含「新增 user + 记忆」，若 miss 基本恒定而 hit 线性增长，
		// 说明固定记忆从未进入缓存前缀，每轮都在重算
		long stableMiss = 0;
		int count = 0;
		for (int i = 1; i < usages.size(); i++) {
			stableMiss += usages.get(i).cacheMiss();
			count++;
		}

		System.out.println();
		System.out.println("========== 结论 ==========");
		System.out.println(">> 观察 1：第 2 轮起每轮 cache_hit 与上轮 prompt_tokens 的差值（Δ）若非 0，");
		System.out.println(">>        该差值即「位置后移导致失效的记忆规模」——记忆每轮都未命中缓存。");
		System.out.println(">> 观察 2：每轮 cache_miss = 新增 usermessage + 记忆，即每次请求真正需要");
		System.out.println(">>        重新计算的不仅有新增的 usermessage，还有那条 per-turn 不变的固定记忆。");
		System.out.printf(">> 第 2 轮起每轮 cache_miss 均值 ≈ %d token（= 单条 usermessage + 固定记忆）%n",
				count == 0 ? 0 : stableMiss / count);
	}

}
