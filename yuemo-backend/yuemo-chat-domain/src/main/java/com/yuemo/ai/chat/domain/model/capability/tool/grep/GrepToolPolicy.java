package com.yuemo.ai.chat.domain.model.capability.tool.grep;

import java.nio.file.Path;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * Grep 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 Grep 的领域决策规则：workspace 注入检查、searchRoot 解析、参数校验（pattern 非空、type 合法、mode 合法、
 * offset 非负）。 返回 {@link GrepDecision}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的文件遍历与正则
 * 匹配 IO 由 infrastructure 层的 {@code GrepToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：决策层不做文件系统 IO（不检查 searchRoot 存在性、不编译 Pattern、不遍历目录）。
 * 仅做参数的纯字符串/集合校验。这些 IO 操作由 executor 处理，保持 domain 层纯净与可独立单元测试。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"workspace != null?"}
 *     B -- 否 --> R1["Reject(缺少工作区上下文)"]
 *     B -- 是 --> C{"pattern 非空?"}
 *     C -- 否 --> R2["Reject(正则不能为空)"]
 *     C -- 是 --> D{"type 合法?"}
 *     D -- 否 --> R3["Reject(不支持的文件类型)"]
 *     D -- 是 --> E{"mode 合法?"}
 *     E -- 否 --> R4["Reject(不支持的输出模式)"]
 *     E -- 是 --> F["解析 searchRoot（path 空则用 cwd）"]
 *     F --> G["SearchContent(cwd, searchRoot, rawPattern, input)"]
 * ```
 * @formatter:on
 */
public class GrepToolPolicy implements ToolPolicy<GrepInput, GrepDecision> {

	/** 合法的文件类型集合（对齐 rg --type 常见类型），供 type 参数校验用。扩展名映射在 executor 维护。 */
	private static final Set<String> VALID_TYPES = Set.of("js", "ts", "tsx", "jsx", "py", "rust", "go", "java", "c",
			"cpp", "h", "cs", "rb", "php", "swift", "kt", "scala", "sh", "sql", "html", "css", "xml", "json", "yaml",
			"md", "txt");

	/** 合法的输出模式集合（用于校验 mode 参数） */
	private static final Set<String> VALID_MODES = Set.of("content", "files_with_matches", "count");

	/** files_with_matches 默认模式 */
	private static final String DEFAULT_MODE = "files_with_matches";

	/**
	 * Grep 的权限匹配输入为 pattern（搜索正则字符串），供 PermissionRule.matchesPattern 匹配。
	 */
	@Override
	public String extractPermissionInput(GrepInput input) {
		return input == null ? null : input.pattern();
	}

	/**
	 * Grep 的路径预检查输入为 path（搜索根目录），与 extractPermissionInput 的 pattern 不同。
	 * <p>
	 * path 可为 null/blank（默认用 cwd，无需越权预检查）。
	 * </p>
	 */
	@Override
	public String extractToolPath(GrepInput input) {
		return input == null ? null : input.path();
	}

	/**
	 * 领域决策：参数校验 + searchRoot 解析。
	 * <p>
	 * 不做文件系统 IO（不检查 searchRoot 存在性、不编译 Pattern、不遍历目录）。 仅做参数的纯字符串/集合校验。
	 * </p>
	 * @param tool 工具聚合根（当前 Grep 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link GrepDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<GrepInput> req) {
		GrepInput in = req.input();

		// 1. workspace 注入检查（自检场景可能未注入）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. pattern 非空校验
		if (in.pattern() == null || in.pattern().isBlank()) {
			return new Reject("错误: 正则表达式不能为空");
		}

		// 3. type 合法性校验（非空时必须在 VALID_TYPES 中）
		if (in.type() != null && !in.type().isBlank() && !VALID_TYPES.contains(in.type().toLowerCase())) {
			return new Reject("错误: 不支持的文件类型: " + in.type() + "，支持的类型: " + VALID_TYPES);
		}

		// 4. mode 合法性校验（output_mode 非空用原值，否则默认 files_with_matches）
		String mode = resolveMode(in);
		if (!VALID_MODES.contains(mode)) {
			return new Reject("错误: 不支持的输出模式: " + in.output_mode() + "，合法值: " + VALID_MODES);
		}

		// 5. offset 非负校验（负值直接返回参数错误）
		if (in.offset() != null && in.offset() < 0) {
			return new Reject("错误: offset 不能为负数: " + in.offset());
		}

		// 6. 解析 searchRoot：path 非空时相对 mainDir 解析，否则用 cwd
		// 仅做路径解析（resolvePath），安全检查由外层 ParallelToolCallingManager 负责（路径越权预检查 +
		// 用户询问）。内层不再需要 pathSafetyBypass 标志协调重复检查。
		Path searchRoot;
		if (in.path() != null && !in.path().isBlank()) {
			try {
				searchRoot = req.workspace().resolvePath(in.path());
			}
			catch (SecurityException e) {
				return new Reject("错误: 安全错误: " + e.getMessage());
			}
			catch (IllegalArgumentException e) {
				return new Reject("错误: " + e.getMessage());
			}
		}
		else {
			searchRoot = req.workspace().cwd();
		}

		// 7. cwd/searchRoot/rawPattern/input 随 Decision 传递，让执行器自包含，无需回溯 request。
		// cwd 是输出路径的相对化基准（对齐 Glob：遍历基于 searchRoot，输出基于 cwd）
		return new GrepDecision.SearchContent(req.workspace().cwd(), searchRoot, in.pattern(), in);
	}

	/**
	 * 解析输出模式：output_mode 非空用原值，否则默认 files_with_matches。
	 */
	private static String resolveMode(GrepInput input) {
		return (input.output_mode() != null && !input.output_mode().isBlank()) ? input.output_mode() : DEFAULT_MODE;
	}

}
