package com.yuemo.ai.chat.domain.model.capability.skill;

import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 引用标记工具：统一管理 prompt 文本中 skill/command/file/directory 引用标记的生成与替换。
 * <p>
 * 标记格式：{@code <yuemo_ref kind="..." .../>}（原 {@code yuemo_slash_lable} 已废弃，前端展示兜底）。
 * </p>
 * <p>
 * 生成端（{@code PromptPartsResolver}）与替换端（{@code MessageStore}）共用本类， 修改标记格式只需改这一处。
 * </p>
 * <p>
 * 路径引用（file/directory）无需描述映射，path 即内容指针，直接正则替换； skill 需按 skillDescriptions
 * 映射替换（仅替换映射中包含的标记）。
 * </p>
 */
public final class ReferenceMarker {

	/** 统一引用标记标签名 */
	public static final String TAG_NAME = "yuemo_ref";

	/** file/directory 标记正则（path 属性，捕获 kind 与 path；标签名取自 {@link #TAG_NAME}，改名不破替换） */
	private static final Pattern FILE_REF = Pattern
		.compile("<" + TAG_NAME + "\\s+kind=\"(file|directory)\"\\s+path=\"([^\"]*)\"\\s*/>");

	/**
	 * 引用标记剥离正则：覆盖 skill/command/file/directory + 兼容旧格式 yuemo_slash_lable。 与前端
	 * stripReferenceMarkers 的 MARKER_RE
	 * 对齐；group(1)=kind、group(2)=name、group(3)=path、group(4)=旧格式 name。
	 */
	private static final Pattern STRIP_REF = Pattern.compile("<" + TAG_NAME
			+ "\\s+kind=\"(skill|command|file|directory)\"(?:\\s+name=\"([^\"]*)\")?(?:\\s+path=\"([^\"]*)\")?\\s*/>"
			+ "|<yuemo_slash_lable\\s+name=\"([^\"]+)\"\\s*/>");

	private ReferenceMarker() {
	}

	/** 生成 skill 引用标记：{@code <yuemo_ref kind="skill" name="x"/>} */
	public static String renderSkill(String skillName) {
		return "<" + TAG_NAME + " kind=\"skill\" name=\"" + skillName + "\"/>";
	}

	/**
	 * 生成文件/目录引用标记：{@code <yuemo_ref kind="file|directory" path="rel"/>}。
	 * <p>
	 * path 值按 Windows 文件名语义假设（禁止 {@code "} 字符），因此无需转义； macOS/Linux 文件名若含 {@code "}
	 * 会破坏标记——可接受的平台假设，不做额外处理。
	 * </p>
	 */
	public static String renderFile(String kind, String relPath) {
		return "<" + TAG_NAME + " kind=\"" + kind + "\" path=\"" + relPath + "\"/>";
	}

	/**
	 * 将绝对路径相对化为相对 cwd 的路径（统一 {@code /} 分隔符）。
	 * <p>
	 * ponytail: 用 startsWith 词法前缀判定，避免字符串拼接路径 API 的平台差异；跨盘符/跨 cwd 返回
	 * null，由调用方回退绝对路径。升级路径：改用 {@link Path#relativize} 前先校验同一根。
	 * </p>
	 * @param cwd 工作区根目录
	 * @param absolutePath 绝对路径（ground truth）
	 * @return 相对路径（{@code /} 分隔），不在 cwd 内返回 null
	 */
	public static String relativize(Path cwd, String absolutePath) {
		String base = cwd.toString().replace('\\', '/').replaceAll("/+$", "");
		String abs = absolutePath.replace('\\', '/');
		if (!abs.startsWith(base + "/")) {
			return null;
		}
		return abs.substring(base.length() + 1);
	}

	/**
	 * 将文本中的引用标记替换为 LLM 短引用。
	 * <p>
	 * skill 仅替换 skillDescriptions 中包含的标记（未匹配保留原样）；file/directory 直接按正则替换。
	 * </p>
	 * @param text 含标记的 prompt 文本
	 * @param skillDescriptions skill name -> description 映射，null 或空则仅替换 file/directory
	 * @return 替换后的文本
	 */
	public static String replaceAll(String text, Map<String, String> skillDescriptions) {
		String result = text;
		if (skillDescriptions != null) {
			for (var entry : skillDescriptions.entrySet()) {
				result = result.replace(renderSkill(entry.getKey()), "[技能: " + entry.getKey() + "]");
				// 兼容旧存储标记（未迁移前持久化的 prompt），同样替换为短引用
				result = result.replace("<yuemo_slash_lable name=\"" + entry.getKey() + "\" />",
						"[技能: " + entry.getKey() + "]");
			}
		}
		Matcher m = FILE_REF.matcher(result);
		StringBuffer sb = new StringBuffer();
		while (m.find()) {
			String kind = m.group(1);
			String path = m.group(2);
			String prefix = "directory".equals(kind) ? "目录" : "文件";
			m.appendReplacement(sb, Matcher.quoteReplacement("[" + prefix + ": " + path + "]"));
		}
		m.appendTail(sb);
		return sb.toString();
	}

	/**
	 * 剥离文本中的引用标记，保留引用对象显示名（skill/command 取 name、file/directory 取 path）， 兼容旧格式
	 * yuemo_slash_lable。用于标题等纯文本展示场景——先剥离再截取，避免 XML 标记泄漏进标题。
	 * @param text 含标记的 prompt 文本
	 * @return 剥离标记后的文本
	 */
	public static String strip(String text) {
		Matcher m = STRIP_REF.matcher(text);
		StringBuffer sb = new StringBuffer();
		while (m.find()) {
			String kind = m.group(1);
			String name = m.group(2);
			String path = m.group(3);
			String legacyName = m.group(4);
			String display = ("file".equals(kind) || "directory".equals(kind)) ? (path != null ? path : "")
					: (name != null ? name : (legacyName != null ? legacyName : ""));
			m.appendReplacement(sb, Matcher.quoteReplacement(display));
		}
		m.appendTail(sb);
		return sb.toString();
	}

}
