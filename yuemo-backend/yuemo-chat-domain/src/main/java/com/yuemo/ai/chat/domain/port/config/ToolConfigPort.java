package com.yuemo.ai.chat.domain.port.config;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.WebSearchProviderChoice;

/**
 * 工具配置端口。
 * <p>
 * domain 层抽象，承载工具业务配置的 record 结构。各 record 仅承载结构，<b>不再做任何默认值兜底</b>—— 默认值由 application.yml
 * 的 {@code yuemo.tools.*} 段提供，{@code BusinessConfigHolder} 启动时通过 {@code Binder}
 * 一次绑定；运行时合并 settings.json 覆盖项得到 current 快照，任何 PATCH 立即重合并并发布事件。
 * </p>
 * <p>
 * 实现方：{@code BusinessConfigHolder} 实现 {@link ToolConfigPort}， {@code current().tools()}
 * 返回的 {@link Web} 已合并完成，各字段为「yml 默认 + json 覆盖」后的最终生效值。
 * </p>
 * <p>
 * 配置示例（application.yml，作为 yml 默认值来源）： <pre>
 * yuemo:
 *   tools:
 *     bash:
 *       default-timeout: 120000
 *       max-timeout: 600000
 *     read:
 *       max-lines: 2000
 *     subagent:
 *       timeout-minutes: 10
 *     web:
 *       search:
 *         timeout-ms: 15000
 *         default-count: 8
 *         bocha:
 *           api-key: ${BOCHA_API_KEY:}
 *           base-url: {@code https://api.bochaai.com/v1/web-search}
 *         searxng:
 *           base-url: {@code http://localhost:8088}
 *         health:
 *           interval-ms: 60000
 *           timeout-ms: 5000
 *         # SERP 引擎列表(配置驱动,启动时按列表生成 SerpSearchEngine 实例)
 *         serp-engines:
 *           - name: baidu
 *             display-name: 百度
 *             base-url: {@code https://www.baidu.com/s}
 *             query-param: wd
 *             extra-params: { ie: utf-8, f: 8 }
 *             timeout-ms: 15000
 *             # user-agent 留空则启用基类内置 UA 池轮换(推荐),填具体 UA 则固定使用
 *             selectors:
 *               result-blocks: ["#content_left div.result.c-container"]
 *               title: h3
 *               snippet: ["div.c-abstract"]
 *               captcha: ["div.passMod_dialog-wrapper"]
 *               extra-block: ["button.timeout-button"]
 *               ad-markers: ["[data-tuiguang]"]
 *             canonical-url-attribute: mu
 *           - name: bing
 *             display-name: 必应
 *             base-url: {@code https://cn.bing.com/search}
 *             query-param: q
 *             # ... 其他引擎配置同上
 *         mega:
 *           engines: baidu,bing,sogou,so360
 *           per-engine-count: 10
 *         # 防反爬配置(所有子引擎共用)
 *         anti-crawl:
 *           delay-min-ms: 500
 *           delay-max-ms: 2000
 *       fetch:
 *         timeout-ms: 30000
 *         max-bytes: 5242880
 * </pre>
 *
 * @see com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder
 */
public interface ToolConfigPort {

	/** Bash/PowerShell 工具配置(超时参数对 Bash/PowerShell 相同,复用同一配置项) */
	Bash bash();

	/** 沙箱工具执行配置(Docker 容器隔离执行双分支开关) */
	Sandbox sandbox();

	/** Read 工具配置 */
	Read read();

	/** 子 Agent 执行配置 */
	Subagent subagent();

	/** Web 工具配置(WebSearch/WebFetch) */
	Web web();

	/** 跨工具通用配置(输出截断等) */
	Common common();

	/** FileEdit 工具配置 */
	FileEdit fileEdit();

	/** FileWrite 工具配置 */
	FileWrite fileWrite();

	/** Workflow 工具配置 */
	Workflow workflow();

	/** Skill 工具配置（SkillScanner/SkillShellExecutor/SkillTool 共用） */
	Skill skill();

	/** Report 工具配置（ReportFindingsTool） */
	Report report();

	/**
	 * Bash/PowerShell 工具配置(超时单位:毫秒,对齐 Claude Code 协议)。
	 *
	 * @param defaultTimeout 默认超时时间(毫秒,协议默认 120000)
	 * @param maxTimeout 最大超时时间(毫秒,协议最大 600000)
	 * @param maxOutputBytes 单流(stdout/stderr)输出捕获最大字节(默认 1048576=1MB,超出截断)
	 * @param powershell Windows PowerShell 专属配置(命令长度上限/探测超时)
	 */
	record Bash(Integer defaultTimeout, Integer maxTimeout, Integer maxOutputBytes, PowerShell powershell) {

		/**
		 * Windows PowerShell 专属配置。
		 *
		 * @param maxCommandLength {@code -EncodedCommand} 参数长度上限(默认 1000000),超出预检拒绝执行
		 * @param detectTimeoutMs pwsh 可用性探测超时(毫秒,默认 3000),超时视为不可用回退 powershell
		 */
		public record PowerShell(Integer maxCommandLength, Long detectTimeoutMs) {
		}

	}

	/**
	 * Docker 沙箱工具执行配置(全局即时生效开关)。
	 *
	 * @param enabled 总开关：true=shell 类工具在沙箱容器内执行，false=本地进程执行(默认)。全局即时生效,修改后后续调用按新值选择策略
	 * @param image 容器镜像(默认 {@code ubuntu:22.04});PoC 验证可用更小的 {@code alpine:3.20}
	 * @param workspaceRoot 容器内工作区根目录(默认 {@code /workspace}),宿主机 workspace cwd 整体 bind
	 * mount 到此
	 */
	record Sandbox(Boolean enabled, String image, String workspaceRoot) {
	}

	/**
	 * Read 工具配置。
	 *
	 * @param maxLines 最大读取行数
	 * @param outputRatio read 单次输出（含行号前缀）占 {@code Common.maxOutputLength()} 的比例（0~1，默认
	 * 0.8）。运行时预算 = {@code maxOutputLength} × {@code outputRatio}，为行号前缀与整体包装预留余量，确保 read
	 * 结果（含行号）不会超过外置阈值而再次触发工具输出外置，避免"读外置文件→再外置"的循环；同时让单次 read 拿到尽可能多的 内容，减少分页次数
	 * @param pdf PDF 读取配置
	 */
	record Read(Integer maxLines, Double outputRatio, Pdf pdf) {

		/**
		 * PDF 读取配置。
		 *
		 * @param maxPages 最大读取页数(默认 20)
		 * @param maxSizeBytes PDF 文件最大字节(默认 52428800=50MB)
		 */
		public record Pdf(Integer maxPages, Long maxSizeBytes) {
		}

	}

	/**
	 * 子 Agent 执行配置。
	 *
	 * @param timeoutMinutes 子 Agent 执行超时时间(分钟,0 表示不超时),默认 10 分钟。 超时后返回明确的超时提示给主
	 * LLM,避免主会话永久挂起。
	 * @param maxDepth 子 Agent 嵌套调用最大深度(安全约束,默认 1=仅允许 1 层嵌套)
	 * @param descriptionLogMaxLength 子 agent 描述日志截断长度(默认 50),用于 InvokeAgentTool 日志输出
	 */
	record Subagent(Long timeoutMinutes, Integer maxDepth, Integer descriptionLogMaxLength) {
	}

	/**
	 * Web 工具配置(WebSearch/WebFetch)。
	 * <p>
	 * 参考 opencode 的双工具架构:WebSearch 用于发现信息(不知道 URL),WebFetch 用于取回内容(已知 URL)。 两个工具
	 * 独立配置,WebSearch 支持 provider 切换(博查/SearXNG/百度),WebFetch 直连目标 URL。
	 * </p>
	 *
	 * @param search WebSearch 工具配置
	 * @param fetch WebFetch 工具配置
	 */
	record Web(Search search, Fetch fetch) {

		/**
		 * WebSearch 工具配置。
		 *
		 * @param timeoutMs HTTP 调用超时(毫秒,默认 15000)
		 * @param defaultCount 默认返回结果数(默认 8)
		 * @param connectTimeoutCapMs 连接阶段超时上限(毫秒,默认 10000),避免单引擎 timeoutMs 过大时连接等待过久
		 * @param provider 用户选定的 provider(三选一: searxng/bocha/anysearch; Mega
		 * 为系统兜底不可选,故不在枚举中); {@code WebSearchToolExecutor.fallbackChain} 读取本字段调用对应
		 * provider, 失败后降级到 Mega
		 * @param bocha 博查 provider 配置
		 * @param searxng SearXNG provider 配置
		 * @param anysearch AnySearch provider 配置
		 * @param serpEngines SERP 引擎配置列表(配置驱动,启动时按列表生成 SerpSearchEngine 实例)
		 * @param mega 多引擎聚合配置
		 * @param antiCrawl 防反爬配置(所有子引擎共用)
		 * @param health 健康探针配置(供 WebSearchProviderHealth 周期 ping SearXNG/Bocha 维护可用性缓存)
		 */
		public record Search(Integer timeoutMs, Integer defaultCount, Integer connectTimeoutCapMs,
				WebSearchProviderChoice provider, Bocha bocha, Anysearch anysearch, SearXng searxng,
				List<SerpEngineConfig> serpEngines, Mega mega, AntiCrawl antiCrawl, Health health) {

			/**
			 * 博查搜索 API 配置。
			 * <p>
			 * 博查是国内可用的 LLM 友好搜索 API,注册送免费额度。 端点:
			 * {@code POST https://api.bochaai.com/v1/web-search}
			 * </p>
			 *
			 * @param apiKey API key(从博查控制台获取,可用环境变量 {@code BOCHA_API_KEY} 注入)
			 * @param baseUrl API 端点(默认 {@code https://api.bochaai.com/v1/web-search})
			 */
			public record Bocha(String apiKey, String baseUrl) {
			}

			/**
			 * AnySearch 统一搜索 API 配置。
			 * <p>
			 * AnySearch 是面向 AI Agent 的统一实时搜索 API,根据查询意图自动路由至最佳数据源并融合排序。 端点:
			 * {@code POST https://api.anysearch.com/v1/search}
			 * </p>
			 *
			 * @param apiKey API key(从 AnySearch 控制台获取,可用环境变量 {@code ANYSEARCH_API_KEY}
			 * 注入; 可留空走匿名,配额/限流更低)
			 * @param baseUrl API 端点(默认 {@code https://api.anysearch.com/v1/search})
			 */
			public record Anysearch(String apiKey, String baseUrl) {
			}

			/**
			 * SearXNG 元搜索引擎配置。
			 * <p>
			 * SearXNG 是开源元搜索引擎,需自部署(Docker 或本机 Python)。 完全免费、无 API key、无配额。 端点:
			 * {@code GET http://host:port/search?format=json&q=...}
			 * </p>
			 *
			 * @param baseUrl SearXNG 实例地址(默认 {@code http://localhost:8088})
			 */
			public record SearXng(String baseUrl) {
			}

			/**
			 * 健康探针配置(供 {@code WebSearchProviderHealth} 周期 ping SearXNG/Bocha 维护可用性缓存,
			 * 支撑三层降级链路 SearXNG → Bocha → Mega)。
			 * <p>
			 * 启动时立即探针一次避免初始空窗, 之后按 {@code intervalMs} 周期探针; 1 次失败即标记不可用, 1 次成功即恢复。 探针超时复用
			 * {@link Search#timeoutMs}（OkHttp 4.x 的 OkHttpClient 未实现 AutoCloseable,
			 * 无法为探针构造 独立的短超时客户端）。
			 * </p>
			 *
			 * @param intervalMs 探针周期(毫秒,默认 60000=1 分钟)
			 */
			public record Health(Integer intervalMs) {
			}

			/**
			 * SERP 引擎配置(配置驱动)。
			 * <p>
			 * 每个 record 描述一个 SERP 抓取引擎(百度/Bing/搜狗/360 等),由 {@code SerpSearchEngine}
			 * 通用实现消费,无需为每个引擎编写独立类。 差异点全部通过本 record 表达:baseUrl、查询参数名、 CSS 选择器集、canonical
			 * URL 属性、超时、UA 等。
			 * </p>
			 * <p>
			 * 防反爬由 {@code AbstractSearchEngine} 统一处理(UA 池轮换/随机延迟/请求头补全);
			 * {@code userAgent} 留空时启用基类内置 UA 池轮换(推荐),填具体 UA 则固定使用。 反爬升级触发验证码时返回
			 * {@code SerpSearchException}(含 {@code Reason.CAPTCHA} 等语义化原因)。
			 * </p>
			 *
			 * @param name 引擎标识(如 {@code baidu}),需与 {@code Mega.engines} 中的名称匹配; 同时作为
			 * {@code SearchEngine.name()} 的返回值,用于 Mega 路由索引
			 * @param displayName 中文显示名(如 {@code 百度}),用于日志和错误信息
			 * @param baseUrl 搜索端点(如 {@code https://www.baidu.com/s})
			 * @param queryParam 查询参数名(如 {@code wd} for 百度、{@code q} for Bing)
			 * @param extraParams 额外固定查询参数(如百度的 {@code ie=utf-8, f=8});可为空或空 Map
			 * @param selectors CSS 选择器集(结果块/标题/摘要/验证码/广告标记等)
			 * @param canonicalUrlAttribute canonical URL 属性名(百度的 {@code mu}、360 的
			 * {@code data-mdurl}); 留空表示无此机制(如 Bing/搜狗)
			 * @param extraBlockSelectors 额外屏蔽选择器列表(命中任一即抛
			 * {@code SerpSearchException},reason=TIMEOUT; 如百度超时页
			 * {@code button.timeout-button}); 留空表示无此机制
			 * @param timeoutMs HTTP 调用超时(毫秒,默认 15000;{@code null} 或 0 表示用
			 * {@link Search#timeoutMs})
			 * @param userAgent 伪装的 User-Agent;留空则启用基类内置 UA 池轮换(推荐)
			 */
			public record SerpEngineConfig(String name, String displayName, String baseUrl, String queryParam,
					Map<String, String> extraParams, SerpSelectors selectors, String canonicalUrlAttribute,
					List<String> extraBlockSelectors, Integer timeoutMs, String userAgent) {

				/**
				 * SERP CSS 选择器集。
				 * <p>
				 * 由 {@code SerpParser} 消费,Jsoup 按 {@link #resultBlocks} 定位结果块, 按
				 * {@link #title} / {@link #link} 提取标题和链接, 按 {@link #descPrimary} /
				 * {@link #descAlt} 多级 fallback 提取摘要, 按 {@link #captcha} 检测验证码页, 按
				 * {@link #adMarkers} / {@link #adTextMarkers} 过滤广告。
				 * </p>
				 *
				 * @param captcha 验证码容器选择器(命中即抛
				 * {@code SerpSearchException},reason=CAPTCHA)
				 * @param resultBlocks 结果块选择器列表(主选择器 + 备选,Jsoup select 时按逗号合并,保留 DOM 顺序)
				 * @param title 标题选择器(在结果块内查找)
				 * @param link 链接选择器(标题内 a 标签;缺失时退到 item 内任意 a[href])
				 * @param descPrimary 摘要主选择器
				 * @param descAlt 摘要备选选择器列表(按序尝试,命中即停)
				 * @param adMarkers 广告标记选择器列表(命中任一即跳过该结果块)
				 * @param adTextMarkers 广告标记文本列表(匹配 span/em/i 内文本,如"广告"/"推广"/"Ad")
				 */
				public record SerpSelectors(String captcha, List<String> resultBlocks, String title, String link,
						String descPrimary, List<String> descAlt, List<String> adMarkers, List<String> adTextMarkers) {
				}
			}

			/**
			 * 多引擎聚合配置(MegaSearchProvider 专用)。
			 * <p>
			 * 参考 OpenSerp {@code /mega/search} 思想:并发查询多个引擎,按归一化 URL 去重, 用
			 * {@code score=sum(1/rank)/engines_queried} 聚类排序,允许部分引擎失败。
			 * </p>
			 *
			 * @param engines 启用的引擎列表(逗号分隔,默认 {@code baidu,bing,sogou,so360}); 名称需与
			 * {@link SerpEngineConfig#name()} 匹配
			 * @param perEngineCount 每个引擎请求的结果数(默认 10;聚类去重后再按 Search.defaultCount 截断)
			 * @param aggregateTimeoutSeconds 多引擎并行聚合的整体等待超时(秒,默认 30)
			 */
			public record Mega(String engines, Integer perEngineCount, Long aggregateTimeoutSeconds) {
			}

			/**
			 * 防反爬配置(所有子引擎共用,由 {@code AbstractSearchEngine} 统一执行)。
			 * <p>
			 * 三层防爬:请求间随机延迟(防频控)、内置 UA 池轮换(防指纹识别)、请求头补全(Referer/Sec-Fetch/Sec-Ch-Ua
			 * 等伪装成真实浏览器导航请求)。子引擎 record 的 {@code userAgent} 字段留空时启用 UA 池轮换, 填具体 UA
			 * 则固定使用(向后兼容)。
			 * </p>
			 *
			 * @param delayMinMs 请求前随机延迟下限(毫秒);{@code delayMaxMs=0} 时表示禁用延迟
			 * @param delayMaxMs 请求前随机延迟上限(毫秒);0 表示禁用延迟,必须大于等于 delayMinMs
			 */
			public record AntiCrawl(Integer delayMinMs, Integer delayMaxMs) {
			}
		}

		/**
		 * WebFetch 工具配置。
		 *
		 * @param timeoutMs HTTP 调用超时(毫秒,默认 30000)
		 * @param maxBytes 响应体最大字节数(默认 5MB=5242880,超出截断)
		 * @param connectTimeoutCapMs 连接阶段超时上限(毫秒,默认 10000),避免 timeoutMs 过大时连接等待过久; 与
		 * {@link Search#connectTimeoutCapMs()} 独立配置(fetch 通常下载大文件,可独立调整)
		 * @param ssrfBlockedHosts SSRF 防护主机黑名单(默认
		 * {@code [localhost, 127.0.0.1, 0.0.0.0, metadata.google.internal, 169.254.169.254]}),
		 * 命中则拒绝抓取
		 * @param filter WebFetch 内容过滤配置(入口瘦身,默认关闭不影响现有行为)
		 */
		public record Fetch(Integer timeoutMs, Long maxBytes, Integer connectTimeoutCapMs,
				List<String> ssrfBlockedHosts, Filter filter) {

			/**
			 * WebFetch 内容过滤配置(入口瘦身,对齐 crawl4ai RelevantContentFilter,进 LLM 前先过滤)。
			 * <p>
			 * {@code default-strategy} 为 LLM 未显式传 {@code filter} 参数时的兜底策略,默认
			 * {@code none}(不过滤),渐进式启用。pruning/bm25 两策略参数对齐 crawl4ai 默认值。
			 * </p>
			 *
			 * @param defaultStrategy 默认过滤策略:none/pruning/bm25(默认 none)
			 * @param pruning pruning 策略参数
			 * @param bm25 bm25 策略参数
			 * @param maxFitChars fit 输出字符上限(默认 20000),超出截断并标记
			 */
			public record Filter(String defaultStrategy, Pruning pruning, Bm25 bm25, Integer maxFitChars) {

				/**
				 * pruning 策略参数(零 LLM 启发式 DOM 剪枝,对齐 crawl4ai PruningContentFilter)。
				 *
				 * @param threshold 复合评分阈值(默认 0.48,fixed 阈值下低于即删除)
				 * @param thresholdType 阈值类型:fixed/dynamic(默认 fixed;dynamic
				 * 按标签重要度/文本占比/链接占比动态调整)
				 * @param minWordThreshold 词数低于该值的节点直接删除(默认 0=不启用)
				 */
				public record Pruning(Double threshold, String thresholdType, Integer minWordThreshold) {
				}

				/**
				 * bm25 策略参数(按 query 相关性过滤,对齐 crawl4ai BM25ContentFilter)。
				 *
				 * @param threshold BM25 相关度阈值(默认 1.0)
				 * @param topK 最多保留的分块数(默认 10),防过滤后合并过大
				 */
				public record Bm25(Double threshold, Integer topK) {
				}
			}
		}
	}

	/**
	 * 跨工具通用配置(所有 CodingTool 子类共用)。
	 *
	 * @param maxOutputLength 工具输出回传 LLM 前的最终字符截断阈值(默认 10000)
	 */
	record Common(Integer maxOutputLength) {
	}

	/**
	 * FileEdit 工具配置。
	 *
	 * @param maxFileSizeBytes 单个文件可被 FileEdit 编辑的最大字节(默认 5242880=5MB)
	 */
	record FileEdit(Long maxFileSizeBytes) {
	}

	/**
	 * FileWrite 工具配置。
	 *
	 * @param maxSize 单次写入字符上限(默认 10000000=10M 字符)
	 * @param structuredContentLimit structured content 序列化字节上限(默认 1048576=1MB),超出截断
	 * @param structuredContentLineLimit structured content 行数上限(默认 1000),超出截断
	 */
	record FileWrite(Integer maxSize, Integer structuredContentLimit, Integer structuredContentLineLimit) {
	}

	/**
	 * Workflow 工具配置。
	 *
	 * @param maxScriptLength 工作流脚本最大字节(默认 524288=512KB)
	 */
	record Workflow(Integer maxScriptLength) {
	}

	/**
	 * Skill 工具配置(SkillScanner/SkillShellExecutor/SkillTool 共用)。
	 *
	 * @param timeoutSeconds skill 脚本执行超时(秒,默认 30),超时中断并返回错误
	 * @param maxNameLength skill 名称最大长度(默认 64),超出拒绝注册
	 * @param maxDescriptionLength skill 描述最大长度(默认 1024),超出截断
	 * @param fileLimit SkillTool 附属文件采样上限(默认 10),执行时采样目录下文件名取前 N 个,超出截断(不读内容)
	 * @param sampleDepth SkillTool 附属文件采样遍历深度(默认 3),限制 Files.walk 递归层数,避免深层嵌套(如
	 * node_modules)导致遍历耗时过长
	 */
	record Skill(Integer timeoutSeconds, Integer maxNameLength, Integer maxDescriptionLength, Integer fileLimit,
			Integer sampleDepth) {
	}

	/**
	 * Report 工具配置(ReportFindingsTool)。
	 *
	 * @param maxFindings report 工具最大发现数(默认 32),超出截断
	 */
	record Report(Integer maxFindings) {
	}

}
