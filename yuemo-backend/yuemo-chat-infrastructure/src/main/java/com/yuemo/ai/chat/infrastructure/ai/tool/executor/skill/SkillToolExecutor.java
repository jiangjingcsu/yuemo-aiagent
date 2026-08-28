package com.yuemo.ai.chat.infrastructure.ai.tool.executor.skill;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.skill.SkillDecision;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;
import com.yuemo.ai.chat.infrastructure.ai.skill.SkillArgumentSubstitutor;
import com.yuemo.ai.chat.infrastructure.ai.skill.SkillShellExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;

import lombok.extern.slf4j.Slf4j;

/**
 * Skill 工具执行器（infrastructure 层，负责 SKILL.md 加载与处理 IO）。
 * <p>
 * 消费 {@link SkillDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.skill.SkillToolPolicy}
 * 决策产生），通过 {@code switch} 穷尽匹配决策类型，执行 SKILL.md 加载、参数替换、内嵌 shell 执行等 IO 操作。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（SkillRegistry 查找、参数替换、shell 执行、附属文件采样）， 不含任何领域决策逻辑
 * （workspace 注入、skill 名非空已在 domain 层完成）。
 * </p>
 *
 * <p>
 * <b>对齐 opencode Skill 工具设计</b>：单一入口 + 即时可用。模型第一轮即可直接调用。
 * 正文从全量缓存的 {@link SkillDefinition#content()} 取，附属文件采样目录下文件名（前 N 个，N 由
 * {@code tools.skill.fileLimit} 配置，排除 SKILL.md），只列名不读内容，让模型用 read 工具按需读。
 * </p>
 *
 * <p>
 * <b>保留的 Claude Code 特性</b>（opencode 没有，yuemo 保留）：
 * <ul>
 * <li>参数替换：$ARGUMENTS、$0、$foo 等占位符 + ${SKILL_DIR} 变量替换</li>
 * <li>内嵌 shell 执行：{@code ```!command```} 和 {@code !`command`} 语法</li>
 * <li>allowedTools 声明：注入 turn 级白名单，后续工具调用免询问（仅跳过 Ask，不覆盖 Deny）</li>
 * </ul>
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TB
 *     A["execute(LoadSkill, ctx)"] --> B["skillRegistry.findByName(name, workspace)"]
 *     B --> C["metadata.content() 取正文(已缓存)"]
 *     C --> D["resolveSkillDir(metadata, cwd)"]
 *     D --> E["argumentSubstitutor.substitute"]
 *     E --> F["shellExecutor.execute"]
 *     F --> G{"allowedTools 非空?"}
 *     G -->|是| H["注入 turn 级白名单"]
 *     G -->|否| I["跳过"]
 *     H --> J["sampleSkillFiles(glob 前 N,不读内容)"]
 *     I --> J
 *     J --> K["renderSkillContent: <skill_content>+正文+<skill_files>"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class SkillToolExecutor implements ToolExecutor<SkillDecision> {

	private static final String SKILL_FILE_NAME = "SKILL.md";

	private final SkillRegistry skillRegistry;

	private final SkillArgumentSubstitutor argumentSubstitutor;

	private final SkillShellExecutor shellExecutor;

	/**
	 * 构造执行器。
	 * @param skillRegistry Skill 注册表，提供 Skill 元数据查询（含全量缓存正文）
	 * @param argumentSubstitutor 参数占位符替换器
	 * @param shellExecutor 内嵌 shell 命令执行器
	 */
	public SkillToolExecutor(SkillRegistry skillRegistry, SkillArgumentSubstitutor argumentSubstitutor,
			SkillShellExecutor shellExecutor) {
		this.skillRegistry = skillRegistry;
		this.argumentSubstitutor = argumentSubstitutor;
		this.shellExecutor = shellExecutor;
	}

	@Override
	public ToolType supportType() {
		return ToolType.SKILL;
	}

	/**
	 * 执行 Skill 加载与处理决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link SkillDecision} 的 sealed 子类型，编译期保证覆盖所有情况。
	 * </p>
	 * @param decision 领域决策（携带 skill 名 + args）
	 * @param ctx 执行上下文（携带 workspace/toolConfigPort 等）
	 * @return 执行结果（text 为 Skill 内容文本，无 structured）
	 */
	@Override
	public ToolExecutionResult execute(SkillDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case SkillDecision.LoadSkill d -> executeLoadSkill(d, ctx);
		};
	}

	/**
	 * 加载并处理 Skill。
	 * @param d 加载 Skill 决策
	 * @param ctx 执行上下文
	 * @return 执行结果（text 为 Skill 内容文本，无 structured）
	 */
	private ToolExecutionResult executeLoadSkill(SkillDecision.LoadSkill d, ToolExecutionContext ctx) {
		try {
			Workspace workspace = ctx.request().workspace();
			Path cwd = workspace.cwd();
			log.info("[SKILL] cwd={} 执行 Skill: {}", cwd, d.skill());

			// 1. 获取 SkillDefinition（含正文 content，全量缓存）
			SkillDefinition metadata = skillRegistry.findByName(d.skill(), workspace)
				.orElseThrow(() -> new IllegalStateException(
						"Skill 不存在: " + d.skill() + "，可用 skills: " + listSkillNames(workspace)));

			// 2. 取正文（已缓存，已去除 frontmatter，无需再读盘）
			String content = metadata.content();

			// 3. 确定 skill 目录（内置 skill 回退到 cwd，用于 shell 执行与 ${SKILL_DIR} 替换）
			Path skillDir = resolveSkillDir(metadata, cwd);

			// 4. 参数替换：$ARGUMENTS、$0、$foo 等占位符 + ${SKILL_DIR} + ${SESSION_ID} 变量替换
			// ponytail: sessionId 传 null——${SESSION_ID} 变量替换需要 sessionId 字符串，
			// 但 ToolCallRequest 已不透传 sessionId（领域 ID 隔离原则）。SkillArgumentSubstitutor
			// 在 sessionId 为 null 时跳过 ${SESSION_ID} 替换，SKILL.md 中的 ${SESSION_ID} 占位符原样保留。
			// 若未来有 skill 强依赖 ${SESSION_ID}，需通过 ctx.callbacks() 增加回调让 application 层提供，
			// 或在 skill 加载阶段由 application 层预替换。当前未发现强依赖场景，按 null 降级。
			content = argumentSubstitutor.substitute(content, d.args(), metadata.argumentNames(), skillDir.toString(),
					null);

			// 5. 内嵌 shell 执行：```!command``` 和 !`command` 语法
			// workspace cwd 作为沙箱容器复用 key 与路径翻译基准（沙箱关闭时被忽略）
			content = shellExecutor.renderEmbeddedShell(content, workspace.cwd(), skillDir);

			// 6. allowedTools 注入 turn 级白名单（skill 加载成功后声明免询问工具，
			// 后续 ParallelToolCallingManager 权限决策时把 Ask 升级为 Allow 跳过询问）
			// DDD：这里只上报事实，白名单写入由 application 层 onSkillAllowedTools 负责，
			// infra 不接触领域实体 TurnToolWhitelistHolder。
			if (!metadata.allowedTools().isEmpty()) {
				ctx.callbacks().onSkillAllowedTools(d.skill(), metadata.allowedTools());
				log.info("[SKILL] allowedTools 注入 turn 级白名单，skill={} allowedTools={}", d.skill(),
						metadata.allowedTools());
			}

			// 7. 采样附属文件名（仅文件系统 skill，前 N 个，不读内容）+ 拼装 opencode 式输出
			// 为了减少LLM的探索，但是如果文件数量庞大，未在清单列出来，就必须LLM自己探索。
			List<String> files = metadata.source() == ResourceScope.EMBEDDED ? List.of()
					: sampleSkillFiles(metadata.skillPath(), ctx);

			return ToolExecutionResult.successText(renderSkillContent(metadata.name(), content, skillDir, files));
		}
		catch (IllegalArgumentException | IllegalStateException e) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
					"错误: " + e.getMessage() + "。请检查能力清单中的 skill 名称。");
		}
		catch (Exception e) {
			log.error("[SKILL] 执行 Skill 失败", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "执行 Skill 失败: " + e.getMessage());
		}
	}

	/**
	 * 采样 skill 目录下的附属文件名（排除 SKILL.md），排序后取前 fileLimit 个。
	 * <p>
	 * 对齐 opencode：只列文件名（绝对路径），不读内容，让模型用 read 工具按需读。 内置 skill（EMBEDDED）无真实目录，不调用此方法。
	 * </p>
	 * <p>
	 * 采样上限与遍历深度均从 {@code tools.skill} 配置段读取（{@link ToolConfigPort.Skill#fileLimit()} 与
	 * {@link ToolConfigPort.Skill#sampleDepth()}），由 BusinessConfigHolder 启动时快速失败保证非 null。
	 * </p>
	 * @param skillDir skill 目录绝对路径
	 * @param ctx 执行上下文（读取 fileLimit/sampleDepth 配置）
	 * @return 采样文件路径列表（绝对路径，最多 fileLimit 个）
	 */
	private List<String> sampleSkillFiles(Path skillDir, ToolExecutionContext ctx) {
		ToolConfigPort.Skill skillCfg = ctx.toolConfigPort().skill();
		int fileLimit = skillCfg.fileLimit();
		int depth = skillCfg.sampleDepth();
		try (Stream<Path> paths = Files.walk(skillDir, depth)) {
			return paths.filter(Files::isRegularFile)
				.filter(p -> !p.getFileName().toString().equals(SKILL_FILE_NAME))
				.map(Path::toString)
				.sorted()
				.limit(fileLimit)
				.toList();
		}
		catch (IOException e) {
			log.warn("[SKILL] 采样附属文件失败: {}", skillDir, e);
			return List.of();
		}
	}

	/**
	 * 拼装 opencode 式结构化输出：{@code <skill_content>} 包裹正文 + Base directory 说明 +
	 * {@code <skill_files>} 采样清单。
	 * @param name skill 名称
	 * @param content 参数替换与 shell 执行后的正文
	 * @param skillDir skill 目录（Base directory）
	 * @param files 采样附属文件路径列表
	 * @return 结构化输出文本
	 */
	private String renderSkillContent(String name, String content, Path skillDir, List<String> files) {
		StringBuilder sb = new StringBuilder();
		sb.append("<skill_content name=\"").append(name).append("\">\n");
		sb.append("# Skill: ").append(name).append("\n\n");
		sb.append(content.trim()).append("\n\n");
		sb.append("Base directory for this skill: ").append(skillDir).append("\n");
		sb.append("Relative paths in this skill (e.g., scripts/, reference/) are relative to this base directory.\n");
		sb.append("Note: file list is sampled.\n\n");
		sb.append("<skill_files>\n");
		for (String file : files) {
			sb.append("<file>").append(file).append("</file>\n");
		}
		sb.append("</skill_files>\n");
		sb.append("</skill_content>");
		return sb.toString();
	}

	/**
	 * 解析 skill 目录路径，用于 shell 执行的工作目录和 ${SKILL_DIR} 变量替换。
	 * <p>
	 * 文件系统 skill（用户级/项目级）的 skillPath 是真实绝对路径，直接使用。 内置 skill（jar 内）的 skillPath 为
	 * null，无真实文件系统路径，回退到 cwd。
	 * </p>
	 */
	private Path resolveSkillDir(SkillDefinition metadata, Path cwd) {
		if (metadata.source() != ResourceScope.EMBEDDED) {
			return metadata.skillPath();
		}
		// 内置 skill 无真实目录，回退到 cwd
		return cwd;
	}

	/** 列出所有可用 skill 名称（逗号分隔），用于错误提示 */
	private String listSkillNames(Workspace workspace) {
		return skillRegistry.listAll(workspace).stream().map(SkillDefinition::name).collect(Collectors.joining(", "));
	}

}
