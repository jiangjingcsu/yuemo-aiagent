package com.yuemo.ai.chat.domain.model.configuration;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;

import java.util.Objects;

/**
 * 权限规则值对象。
 * <p>
 * 描述一条权限匹配规则：针对某个权限名（工具名或元权限），按输入模式匹配后产生指定效果。 不可变，三字段 record，用于
 * {@link com.yuemo.ai.chat.domain.model.agent.AgentDefinition} 的 permissions 列表。
 * </p>
 * <p>
 * 匹配语义：
 * </p>
 * <ul>
 * <li>{@code permission} - 权限名（工具名或元权限），"*" 表示匹配任意</li>
 * <li>{@code pattern} - 输入模式（"*" 表示匹配任意输入）</li>
 * <li>{@code effect} - 匹配后的效果（ALLOW/DENY/ASK）</li>
 * </ul>
 *
 * @param permission 权限名（工具名或元权限，"*" 表示匹配任意）
 * @param pattern 输入模式（"*" 表示匹配任意输入）
 * @param effect 匹配后的效果
 */
public record PermissionRule(String permission, String pattern, PermissionEffect effect) {

	/** 通配符：匹配任意工具名或任意输入 */
	private static final String WILDCARD_ALL = "*";

	public PermissionRule {
		Objects.requireNonNull(permission, "permission 不能为空");
		Objects.requireNonNull(pattern, "pattern 不能为空");
		Objects.requireNonNull(effect, "effect 不能为空");
	}

	/**
	 * 判断本规则是否匹配指定工具名。
	 * <p>
	 * 业务规则：permission 为 "*" 时匹配任意工具名，否则要求精确匹配。
	 * </p>
	 * @param toolName 工具名
	 * @return 是否匹配
	 */
	public boolean matchesPermission(String toolName) {
		if (WILDCARD_ALL.equals(permission)) {
			return true;
		}
		return permission.equals(toolName);
	}

	/**
	 * 判断本规则的 pattern 是否匹配指定输入字符串。
	 * <p>
	 * 业务规则：pattern 为 "*" 时匹配任意输入；否则使用简单 glob 匹配（支持 {@code *} 任意字符序列、{@code ?} 单字符）。
	 * 大小写敏感。
	 * </p>
	 * <p>
	 * 使用场景：工具执行前按输入（文件路径/命令字符串等）评估权限规则。 调用方负责从工具输入中提取规范化字符串（如 edit 工具提取 file_path、bash
	 * 工具提取命令字符串）。
	 * </p>
	 * <p>
	 * 与 {@link #matchesPermission(String)} 协同：完整匹配需两者都通过，由 PermissionEvaluator
	 * 统一编排（findLast + 默认效果语义）。
	 * </p>
	 * @param input 输入字符串（工具自行提取），null 视为空串
	 * @return 是否匹配
	 */
	public boolean matchesPattern(String input) {
		if (WILDCARD_ALL.equals(pattern)) {
			return true;
		}
		String safeInput = input == null ? "" : input;
		return globMatch(pattern, safeInput);
	}

	/**
	 * 简单 glob 匹配：仅支持 {@code *}（任意字符序列）和 {@code ?}（单字符）。大小写敏感。
	 * <p>
	 * ponytail: 不支持 {@code **} 递归目录、不支持 {@code {a,b}} 分组。复杂匹配场景需手写多条规则。 算法：双指针 DP，O(m*n)
	 * 时间复杂度，对权限规则短字符串足够；后续如有性能需求可换缓存编译正则。
	 * </p>
	 * @param pattern glob 模式（非 "*"，由 {@link #matchesPattern} 提前短路）
	 * @param input 待匹配字符串
	 * @return 是否匹配
	 */
	private static boolean globMatch(String pattern, String input) {
		int m = pattern.length();
		int n = input.length();
		boolean[][] dp = new boolean[m + 1][n + 1];
		dp[0][0] = true;
		// pattern 前缀全为 * 时可匹配空串
		for (int i = 1; i <= m; i++) {
			if (pattern.charAt(i - 1) == '*') {
				dp[i][0] = dp[i - 1][0];
			}
		}
		for (int i = 1; i <= m; i++) {
			char pc = pattern.charAt(i - 1);
			for (int j = 1; j <= n; j++) {
				char sc = input.charAt(j - 1);
				if (pc == '*') {
					// * 匹配零次（dp[i-1][j]）或多次（dp[i][j-1]）
					dp[i][j] = dp[i - 1][j] || dp[i][j - 1];
				}
				else if (pc == '?' || pc == sc) {
					dp[i][j] = dp[i - 1][j - 1];
				}
			}
		}
		return dp[m][n];
	}

}
