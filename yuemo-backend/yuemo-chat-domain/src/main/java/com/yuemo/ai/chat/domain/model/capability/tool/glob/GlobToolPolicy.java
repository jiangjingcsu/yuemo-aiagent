package com.yuemo.ai.chat.domain.model.capability.tool.glob;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.regex.PatternSyntaxException;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * Glob 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 Glob 的领域决策规则：workspace 注入检查、searchRoot 解析（path 为空时用 cwd）、glob 模式语法校验。
 * 返回 {@link GlobDecision}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的文件遍历 IO 由
 * infrastructure 层的 {@code GlobToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：决策层不做文件系统 IO（不检查 searchRoot 存在性、不检查是否目录、不构造 PathMatcher 遍历）。
 * 仅做 glob 语法的纯字符串校验（{@code PatternSyntaxException} 由 {@code getPathMatcher("glob:...")} 抛出，
 * 不涉及文件系统访问）。这些 IO 校验由 executor 处理，保持 domain 层纯净与可独立单元测试。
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
 *     B -- 是 --> C["解析 searchRoot（path 空则用 cwd）"]
 *     C --> D["glob 语法校验（getPathMatcher）"]
 *     D --> E{"语法合法?"}
 *     E -- 否 --> R2["Reject(glob 模式语法错误)"]
 *     E -- 是 --> F["归一化 limit（null→MAX_VALUE，<1→1）"]
 *     F --> G["SearchFiles(cwd, searchRoot, rawPattern, rawPath, limit)"]
 * ```
 * @formatter:on
 */
public class GlobToolPolicy implements ToolPolicy<GlobInput, GlobDecision> {

	/**
	 * Glob 的权限匹配输入为 pattern（glob 模式字符串），供 PermissionRule.matchesPattern 匹配。
	 */
	@Override
	public String extractPermissionInput(GlobInput input) {
		return input == null ? null : input.pattern();
	}

	/**
	 * Glob 的路径预检查输入为 path（搜索根目录），与 extractPermissionInput 的 pattern 不同。
	 * <p>
	 * path 可为 null/blank（默认用 cwd，无需越权预检查）。
	 * </p>
	 */
	@Override
	public String extractToolPath(GlobInput input) {
		return input == null ? null : input.path();
	}

	/**
	 * 领域决策：参数校验 + searchRoot 解析 + glob 语法校验。
	 * <p>
	 * 不做文件系统 IO（不检查 searchRoot 存在性、不检查是否目录、不构造 PathMatcher 遍历）。 仅做 glob 语法的纯字符串校验。
	 * </p>
	 * @param tool 工具聚合根（当前 Glob 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link GlobDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<GlobInput> req) {
		GlobInput in = req.input();

		// 1. workspace 注入检查（自检场景可能未注入）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		Path cwd = req.workspace().cwd();

		// 2. 解析 searchRoot：path 非空时相对 mainDir 解析，否则用 cwd
		// 仅做路径解析（resolvePath），安全检查由外层 ParallelToolCallingManager 负责（路径越权预检查 +
		// 用户询问）。内层不再需要 pathSafetyBypass 标志协调重复检查。
		Path searchRoot;
		String rawPath = in.path();
		if (rawPath != null && !rawPath.isBlank()) {
			try {
				searchRoot = req.workspace().resolvePath(rawPath);
			}
			catch (SecurityException e) {
				return new Reject("错误: 安全错误: " + e.getMessage());
			}
			catch (IllegalArgumentException e) {
				return new Reject("错误: " + e.getMessage());
			}
		}
		else {
			searchRoot = cwd;
		}

		// 3. glob 模式语法校验（PatternSyntaxException 由 getPathMatcher 抛出，纯字符串校验不涉及 IO）
		// ponytail: 此处构造 PathMatcher 仅用于语法校验，executor 会重新构造一份使用。两次构造开销可接受（每次工具调用一次）。
		try {
			FileSystems.getDefault().getPathMatcher("glob:" + in.pattern());
		}
		catch (PatternSyntaxException e) {
			return new Reject("错误: glob 模式语法错误: " + in.pattern() + " — " + e.getMessage());
		}

		// 4. 归一化 limit：null 表示不限制（返回 MAX_VALUE），非 null 则 clamp 到 ≥1
		int limit = resolveLimit(in.limit());

		// 5. rawPattern 与 rawPath 随 Decision 传递，让执行器自包含，无需回溯 request
		return new GlobDecision.SearchFiles(cwd, searchRoot, in.pattern(), rawPath, limit);
	}

	/**
	 * 解析 limit 参数：null 表示不限制（返回 {@link Integer#MAX_VALUE}），非 null 则 clamp 到 ≥1。
	 * <p>
	 * 对齐 opencode 新版理念——默认不限制，LLM 想限制才传 limit。由 token 天花板自然约束， 工具层不替 LLM 操心。
	 * </p>
	 * @param limit LLM 传入的 limit（可为 null，null 表示不限制）
	 * @return 有效的 limit 值（≥1 或 {@link Integer#MAX_VALUE}）
	 */
	private static int resolveLimit(Integer limit) {
		if (limit == null) {
			return Integer.MAX_VALUE;
		}
		return Math.max(1, limit);
	}

}
