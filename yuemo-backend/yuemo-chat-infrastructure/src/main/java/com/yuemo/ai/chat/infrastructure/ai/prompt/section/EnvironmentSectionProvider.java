package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 环境信息段拼装器（ENVIRONMENT）。
 * <p>
 * <b>USER 通道</b>：环境段为易变段（cwd/日期每会话变化），按统一构建机制归入 USER 通道，拼接于规则（rules/Yuemo.md）
 * 之后、用户消息末尾（对齐 Claude Code 将环境信息放在末尾的设计）。多变内容不入 SYSTEM 通道——避免 cwd/日期变化
 * 连累 SYSTEM 稳定段前缀缓存失效。
 * </p>
 * <p>
 * 启动时收集静态环境信息（平台/Shell/OS/isGit）并缓存为不可变模板，{@link #provide}
 * 时拼接 cwd、用户时区（{@code ZoneId.systemDefault()}，日期按该时区计算，便于 LLM 依据用户时区反馈时间相关消息）
 * 与当天日期——除 bash 可达性 {@link ToolReachabilityPort} 每 turn 探测一次外零子进程，对齐 claude-code 的零子进程哲学。
 * </p>
 * <p>
 * <b>bash 可用性</b>：由 infrastructure 的 {@code ToolReachabilityAnalyser} 每 turn 装配前探测一次，
 * 本类经 {@link ToolReachabilityPort#current()} 读当前 turn 快照产出 "- Bash: 可用/不可用（请使用 PowerShell）" 行，
 * 与 application 层工具过滤（探测不可用时剔除 Bash 工具）同源，确保环境段文案与 LLM 可见工具集一致；装好 bash 后无需重启即可自动识别。
 * </p>
 * <p>
 * ponytail: 直接调用 {@code System.getProperty()} 收集静态信息。这些是 JVM 内属性查询，
 * 不涉及外部资源（文件/网络），从 ponytail 角度可接受；bash 探测是必要的子进程调用（无替代方案），
 * 已由 {@code ToolReachabilityAnalyser} 通过 Windows 系统检查 + 2 秒超时限制影响范围。天花板是若未来需要执行更多子进程探测（如 git rev-parse），
 * 应抽离到独立的 EnvironmentInfoCollector。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["构造 EnvironmentSectionProvider"] --> B["JVM属性 + 文件系统探测收集静态信息"]
 *     B --> F["拼接 staticSection 模板（不含 bash 行）"]
 *     T["ToolReachabilityAnalyser 每 turn 探测"] --> C["ToolReachabilityPort.current()"] --> G["provide(ctx)"]
 *     F --> G
 *     G["provide(ctx)"] --> H["拼接 cwd + staticSection + Bash 行 + 当天日期"]
 *     H --> I["包装为 PromptSection(ENVIRONMENT, USER)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class EnvironmentSectionProvider implements PromptSectionProvider {

	/** 环境段标题（标题后空一行，对齐 SystemPromptSectionProvider 格式规范；保留英文标题对齐 Claude Code 协议） */
	private static final String ENV_HEADER = "# Environment\n\n";

	/** 业务配置端口，用于读取 prompt 段配置（gitRootMaxDepth） */
	private final BusinessConfigPort configPort;

	/** Bash 可达性端口（每 turn 已由上下文组装器探测，{@link #provide} 时读当前快照产出 "- Bash:" 行，与工具过滤同源） */
	private final ToolReachabilityPort reachabilityPort;

	/** 静态信息文本模板（JVM 生命周期内不变，启动时构建）；bash 行除外，其随每 turn 可达性动态生成 */
	private final String staticSection;

	/**
	 * 启动时构建静态环境信息。
	 * <p>
	 * 注意：gitRootMaxDepth 从配置读取，在启动时执行一次并缓存， 修改该配置需重启生效。bash 可用性改为每 turn 按
	 * {@link ToolReachabilityPort#current()} 动态产出（装好 bash 后无需重启，下一 turn 自动识别），真源自
	 * infrastructure 的 {@code ToolReachabilityAnalyser}，与工具过滤共用同一份探测事实。
	 * </p>
	 * @param configPort 业务配置端口
	 * @param reachabilityPort 工具运行时可达性端口（读当前 turn 的 bash 可达性文案）
	 */
	public EnvironmentSectionProvider(BusinessConfigPort configPort, ToolReachabilityPort reachabilityPort) {
		this.configPort = configPort;
		this.reachabilityPort = reachabilityPort;
		ChatSettings.Prompt prompt = resolvePrompt();
		int gitRootMaxDepth = prompt != null ? prompt.gitRootMaxDepth() : 10;
		String osName = System.getProperty("os.name", "unknown");
		String osVersion = System.getProperty("os.version", "unknown");
		String osArch = System.getProperty("os.arch", "unknown");
		String platform = resolvePlatform(osName);
		String shell = resolveShell(osName);
		boolean isGit = checkGitRepo(gitRootMaxDepth);
		this.staticSection = "- 是否 git 仓库: " + isGit + "\n" + "- 平台: " + platform + "\n" + "- Shell: " + shell + "\n"
				+ "- OS 版本: " + osName + " " + osVersion + " (" + osArch + ")\n";
		log.info("[ENVIRONMENT] 静态环境信息已缓存: platform={}, os={} {} ({}), shell={}, isGit={}", platform, osName, osVersion,
				osArch, shell, isGit);
	}

	/** 从配置读取 chat.prompt 段，缺失时返回 null（由调用方兜底默认值） */
	private ChatSettings.Prompt resolvePrompt() {
		var chat = configPort.current().chat();
		return chat != null ? chat.prompt() : null;
	}

	@Override
	public SectionKey sectionKey() {
		return UserSectionKey.ENVIRONMENT;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		Path cwd = ctx.workspace().cwd();
		String cwdStr = cwd != null ? cwd.toString() : "unknown";
		// 用户时区取系统默认时区，日期按该时区计算，便于 LLM 依据用户时区反馈时间相关消息
		ZoneId zone = ZoneId.systemDefault();
		// TODO(cache): 跨天缓存失效问题——本行每 turn 重渲染 LocalDate.now()，而日期行位于 USER 通道稳定前缀内、
		// 全部对话历史之前，跨天后的首次请求会使日期行之后的压缩注 + 全部历史缓存一次性失效（每会话每天一次，非每 turn）。
		// 暂不修改：0 点前后使用频率低，且次日再访问时 KV 缓存（数小时~数天 TTL）大概率已自然过期，实际增量损耗趋近于零；
		// 日活长会话若在意每天一次的全价历史重算，按 docs/plans/2026-08-24-frozen-date-cache-design.md 的
		// 冻结日期三件套方案改造（冻结基线 + 尾部通知 + 压缩归位，对齐 Claude Code，源码对照见
		// docs/agent-research/2026-08-24-kv-cache-memory-injection.md 后记二）。
		LocalDate today = LocalDate.now(zone);
		String text = ENV_HEADER + "- 工作目录: " + cwdStr + "\n" + staticSection + "- Bash: "
				+ reachabilityPort.current().bashDescription() + "\n" + "- 时区: " + zone.getId() + "\n" + "- 当前日期: "
				+ today;
		return List.of(new PromptSection(UserSectionKey.ENVIRONMENT, text));
	}

	/**
	 * 根据操作系统名规范化平台标识（对齐 claude-code 的 env.platform：win32/linux/darwin 三选一）。
	 * @param osName 操作系统名（{@code System.getProperty("os.name")}）
	 * @return 平台标识
	 */
	private String resolvePlatform(String osName) {
		String lower = osName.toLowerCase(Locale.ROOT);
		if (lower.contains("win")) {
			return "win32";
		}
		if (lower.contains("mac") || lower.contains("darwin")) {
			return "darwin";
		}
		return "linux";
	}

	/**
	 * 根据 JVM 启动目录（user.dir）向上递归判断是否位于 git 仓库（对齐 claude-code 的 findGitRoot 文件系统 探测语义，不执行
	 * {@code git rev-parse} 子进程）。
	 * @param maxDepth 向上递归查找的最大层数
	 * @return true 表示当前位于 git 仓库
	 */
	private boolean checkGitRepo(int maxDepth) {
		String userDir = System.getProperty("user.dir");
		if (userDir == null) {
			return false;
		}
		Path dir = Path.of(userDir).toAbsolutePath();
		for (int i = 0; i < maxDepth && dir != null; i++) {
			if (Files.isDirectory(dir.resolve(".git"))) {
				return true;
			}
			dir = dir.getParent();
		}
		return false;
	}

	/**
	 * 根据操作系统名推断 Shell（零子进程，不执行 {@code which pwsh} 等探测命令）。
	 * <p>
	 * 对齐 claude-code 的零子进程哲学：Windows 上 yuemo 内置 PowerShellTool（默认 pwsh，回退 powershell），
	 * 因此直接写 "PowerShell"；POSIX 上读 SHELL 环境变量，未设置则 "unknown"。 不真实探测 Shell 可用性，
	 * 天花板是无法反映用户自定义 Shell 偏好，以后若需精确可改为执行探测命令。
	 * </p>
	 * @param osName 操作系统名（{@code System.getProperty("os.name")}）
	 * @return Shell 描述文本
	 */
	private String resolveShell(String osName) {
		String lower = osName.toLowerCase(Locale.ROOT);
		if (lower.contains("win")) {
			return "PowerShell";
		}
		String shell = System.getenv("SHELL");
		return shell != null && !shell.isBlank() ? shell : "unknown";
	}

}
