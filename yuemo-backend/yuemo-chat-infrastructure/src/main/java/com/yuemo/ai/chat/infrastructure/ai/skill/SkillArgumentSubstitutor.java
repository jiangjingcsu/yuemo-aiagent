package com.yuemo.ai.chat.infrastructure.ai.skill;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/**
 * Skill 参数占位符替换器。
 * <p>
 * 对齐 Claude Code 的 {@code substituteArguments} + 变量替换逻辑，在 SkillTool 加载 SKILL.md 后执行参数替换。
 * </p>
 *
 * <p>
 * <b>支持的占位符（6 种）</b>：
 * <ul>
 * <li>{@code $ARGUMENTS} → 完整参数字符串（原样替换，不拆分）</li>
 * <li>{@code $ARGUMENTS[0]}、{@code $ARGUMENTS[1]} → 按位置索引的参数（shell-quote 风格拆分）</li>
 * <li>{@code $0}、{@code $1} → 位置索引简写（等价于 $ARGUMENTS[0]）</li>
 * <li>{@code $foo}、{@code $bar} → 命名参数（需 frontmatter arguments 声明，按位置映射）</li>
 * <li>{@code ${SKILL_DIR}} → skill 目录绝对路径</li>
 * <li>{@code ${SESSION_ID}} → 当前会话 ID</li>
 * </ul>
 *
 * <p>
 * <b>追加规则</b>：若内容中无任何占位符且 args 非空，则在内容末尾追加 {@code \n\nARGUMENTS: {args}}。
 * </p>
 *
 * <p>
 * ponytail: 参数拆分使用简单的空格分隔，不支持 shell-quote 的引号嵌套。当前覆盖绝大多数场景；若未来需要复杂参数解析，可替换为 shell-quote
 * 库。
 * </p>
 */
@Component
public class SkillArgumentSubstitutor {

	/** $ARGUMENTS[0]、$ARGUMENTS[1] 等位置索引占位符 */
	private static final Pattern INDEXED_PATTERN = Pattern.compile("\\$ARGUMENTS\\[(\\d+)]");

	/** $0、$1 等位置索引简写占位符（后面不能跟字母数字下划线，避免误匹配变量名） */
	private static final Pattern SHORTHAND_PATTERN = Pattern.compile("\\$(\\d+)(?!\\w)");

	/** ${SKILL_DIR} 变量 */
	private static final Pattern SKILL_DIR_PATTERN = Pattern.compile("\\$\\{SKILL_DIR}");

	/** ${SESSION_ID} 变量 */
	private static final Pattern SESSION_ID_PATTERN = Pattern.compile("\\$\\{SESSION_ID}");

	/**
	 * 执行参数替换和变量替换。
	 * @param content SKILL.md 内容（已去除 frontmatter）
	 * @param args 原始参数字符串（可为 null 或空）
	 * @param argumentNames 命名参数列表（从 frontmatter arguments 解析）
	 * @param skillDir skill 目录绝对路径
	 * @param sessionId 当前会话 ID（可为 null，为 null 时跳过 ${SESSION_ID} 替换）
	 * @return 替换后的内容
	 */
	public String substitute(String content, String args, List<String> argumentNames, String skillDir,
			String sessionId) {
		if (content == null || content.isEmpty()) {
			return content;
		}

		String result = content;
		String effectiveArgs = (args != null) ? args : "";

		// 1. 命名参数替换：$foo → parsedArgs[0]，$bar → parsedArgs[1]...
		List<String> parsedArgs = parseArguments(effectiveArgs);
		if (argumentNames != null && !argumentNames.isEmpty()) {
			for (int i = 0; i < argumentNames.size(); i++) {
				String name = argumentNames.get(i);
				if (name == null || name.isBlank()) {
					continue;
				}
				// 匹配 $name，但不匹配 $name[...] 或 $nameXxx
				Pattern namedPattern = Pattern.compile("\\$" + Pattern.quote(name) + "(?![\\[\\w])");
				String value = (i < parsedArgs.size()) ? parsedArgs.get(i) : "";
				result = namedPattern.matcher(result).replaceAll(Matcher.quoteReplacement(value));
			}
		}

		// 2. 位置索引替换：$ARGUMENTS[0]、$ARGUMENTS[1]
		Matcher indexedMatcher = INDEXED_PATTERN.matcher(result);
		StringBuilder sb = new StringBuilder();
		while (indexedMatcher.find()) {
			int index = Integer.parseInt(indexedMatcher.group(1));
			String value = (index < parsedArgs.size()) ? parsedArgs.get(index) : "";
			indexedMatcher.appendReplacement(sb, Matcher.quoteReplacement(value));
		}
		indexedMatcher.appendTail(sb);
		result = sb.toString();

		// 3. 简写位置替换：$0、$1
		Matcher shorthandMatcher = SHORTHAND_PATTERN.matcher(result);
		sb = new StringBuilder();
		while (shorthandMatcher.find()) {
			int index = Integer.parseInt(shorthandMatcher.group(1));
			String value = (index < parsedArgs.size()) ? parsedArgs.get(index) : "";
			shorthandMatcher.appendReplacement(sb, Matcher.quoteReplacement(value));
		}
		shorthandMatcher.appendTail(sb);
		result = sb.toString();

		// 4. 完整参数替换：$ARGUMENTS
		result = result.replace("$ARGUMENTS", effectiveArgs);

		// 5. 无占位符时追加参数
		if (result.equals(content) && !effectiveArgs.isEmpty()) {
			result = result + "\n\nARGUMENTS: " + effectiveArgs;
		}

		// 6. 变量替换
		if (skillDir != null) {
			result = SKILL_DIR_PATTERN.matcher(result).replaceAll(Matcher.quoteReplacement(skillDir));
		}
		if (sessionId != null) {
			result = SESSION_ID_PATTERN.matcher(result).replaceAll(Matcher.quoteReplacement(sessionId));
		}

		return result;
	}

	/**
	 * 将参数字符串拆分为单个参数。
	 * <p>
	 * ponytail: 使用简单空格分隔，不支持 shell-quote 的引号嵌套（如 "hello world" 会被拆为两个参数）。当前覆盖绝大多数场景；
	 * 若未来需要复杂参数解析，可替换为 shell-quote 库。
	 * </p>
	 */
	private List<String> parseArguments(String args) {
		List<String> result = new ArrayList<>();
		if (args == null || args.isBlank()) {
			return result;
		}
		for (String part : args.split("\\s+")) {
			if (!part.isEmpty()) {
				result.add(part);
			}
		}
		return result;
	}

}
