package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 内置 Agent 标识枚举
 *
 * <p>
 * 枚举编译期固定的 8 个内置 Agent id。用户通过 markdown 文件加载 或 LLM 生成的 Agent id 不在本枚举内，仍以 String 形式传入
 * {@code agentRegistry.findById(String)}。
 *
 * <p>
 * <b>归属说明</b>：原各 AgentDefinition 内分散定义 {@code public static final String AGENT_ID}，
 * 调用方写裸字符串字面量（如 {@code agentRegistry.findById("compaction")}），无单一事实源且拼写错误 编译期无法发现。本枚举作为内置
 * id 的常量中心，消除分散定义与硬编码字面量。
 *
 * <p>
 * <b>扩展性说明</b>：{@code findById} 等方法签名仍为 {@code String}， 不强制约束只能传枚举值，用户自定义 Agent id
 * 不受影响。枚举仅用于"内置 id 的常量中心"， 非参数类型约束。
 *
 * <p>
 * <b>不包含的标识</b>：{@code _generator}（AgentGenerator 内部使用，不注册到 registry， 不是可查询的 Agent
 * id）不纳入本枚举。
 *
 * <p>
 * <b>属性对照表</b>： <pre>
 * | 枚举值       | code             | mode    | hidden | 用途说明                    |
 * |--------------|------------------|---------|--------|-----------------------------|
 * | CODER        | "coder"          | PRIMARY | false  | 默认主 Agent，通用主助手      |
 * | GENERAL      | "general"        | SUBAGENT| false  | 通用子 Agent，Agent 工具调度  |
 * | EXPLORE      | "explore"        | SUBAGENT| false  | 文件搜索专家子 Agent         |
 * | COMPACTION   | "compaction"     | PRIMARY | true   | 上下文压缩 hidden Agent      |
 * | TITLE        | "title-generator"| PRIMARY | true   | 会话标题生成 hidden Agent    |
 * | TRANSLATOR   | "translator"     | PRIMARY | false  | 中英文互译助手               |
 * | VERIFIER     | "verifier"       | SUBAGENT| false  | 独立对抗验证子 Agent         |
 * | CODE_REVIEWER| "code-reviewer"  | SUBAGENT| false  | 代码规范审查子 Agent         |
 * | MEMORY_EXTRACT| "memory-extractor"| PRIMARY | true   | 记忆提取 hidden Agent          |
 * | MEMORY_DISTILL| "memory-distiller"| PRIMARY | true   | 记忆蒸馏 hidden Agent          |
 * | MEMORY_REFLECT| "memory-reflector"| PRIMARY | true   | 记忆反思 hidden Agent          |
 * </pre>
 */
public enum BuiltinAgentId {

	/** 默认主 Agent，通用编码助手 */
	CODER("coder", "默认主 Agent，通用编码助手"),

	/** 通用子 Agent，可处理多种类型任务 */
	GENERAL("general", "通用子 Agent，可处理多种类型任务"),

	/** 文件搜索专家子 Agent */
	EXPLORE("explore", "文件搜索专家子 Agent"),

	/** 上下文压缩 hidden Agent */
	COMPACTION("compaction", "上下文压缩 hidden Agent"),

	/** 会话标题生成 hidden Agent（对应 agents/title-generator.md） */
	TITLE("title-generator", "会话标题生成 hidden Agent"),

	/** 中英文互译助手（可切换主 Agent，绑定 agnes 模型） */
	TRANSLATOR("translator", "中英文互译助手"),

	/** 独立对抗验证子 Agent（验证改动是否生效，只出结论不写代码） */
	VERIFIER("verifier", "独立对抗验证子 Agent"),

	/** 代码规范审查子 Agent（审查风格/架构/安全/回归，只给建议不写代码） */
	CODE_REVIEWER("code-reviewer", "代码规范审查子 Agent"),

	/** 记忆提取 hidden Agent（从用户输入蒸馏长期事实） */
	MEMORY_EXTRACT("memory-extractor", "记忆提取 hidden Agent"),

	/** 记忆蒸馏 hidden Agent（合并同类碎片、标记过时记忆） */
	MEMORY_DISTILL("memory-distiller", "记忆蒸馏 hidden Agent"),

	/** 记忆反思 hidden Agent（把用户纠正/工具失败提炼为规则） */
	MEMORY_REFLECT("memory-reflector", "记忆反思 hidden Agent"),

	/** 记忆取代判定 hidden Agent（判定新旧记忆是取代关系还是共存关系） */
	MEMORY_SUPERSEDE_JUDGE("memory-supersede-judge", "记忆取代判定 hidden Agent");

	private static final Map<String, BuiltinAgentId> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(BuiltinAgentId::code, Function.identity()));

	private final String code;

	private final String desc;

	BuiltinAgentId(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	/**
	 * 返回 code 值（JSON 序列化输出此值）
	 * @return code 字符串
	 */
	@JsonValue
	public String code() {
		return code;
	}

	/**
	 * 返回中文描述
	 * @return 描述文本
	 */
	public String desc() {
		return desc;
	}

	/**
	 * 根据 code 字符串反查枚举常量
	 * @param code code 字符串
	 * @return 对应枚举常量
	 * @throws IllegalArgumentException 未知 code 时抛出
	 */
	@JsonCreator
	public static BuiltinAgentId fromCode(String code) {
		BuiltinAgentId id = CODE_MAP.get(code);
		if (id == null) {
			throw new IllegalArgumentException("未知的内置 Agent id: " + code);
		}
		return id;
	}

}
