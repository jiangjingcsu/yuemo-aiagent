package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 资源来源层级枚举（统一标识 Agent / Skill / Tool / Rule / YuemoMd 等资源的来源层级）。
 * <p>
 * 替代历史的 {@code SkillSource}（USER 改名为 GLOBAL）与 {@code YuemoMdDefinition.Scope}（内部枚举），
 * 让所有资源统一通过 {@code scope} 字段标识来源层级，前端可按统一字段分类显示（内置 / 全局级 / 项目级）。
 * </p>
 *
 * <p>
 * <b>同名覆盖优先级</b>（仅 Agents/Skills 适用，Rules/YuemoMd 是叠加保留不覆盖）： 项目级 &gt; 全局级 &gt;
 * 内置（内置生效优先级最低，可被用户级/项目级替换， 便于用外置 skill/agent 覆盖内置默认行为；项目级可覆盖全局级）。优先级由
 * {@link #priority()} 表达：值越大优先级越高，合并时低优先级先 put 被高优先级覆盖。
 * </p>
 *
 * <ul>
 * <li>{@code EMBEDDED} - 内置：classpath 内置资源，优先级最低，可被全局级/项目级同名替换（0）</li>
 * <li>{@code GLOBAL} - 全局级：{@code ~/.yuemoagent/...}，全局可用，覆盖同名内置（1）</li>
 * <li>{@code PROJECT} - 项目级：{@code <cwd>/.yuemoagent/...}，项目内可用，覆盖同名全局级/内置（2）</li>
 * </ul>
 *
 * <p>
 * <b>各资源的 scope 取值范围</b>：
 * <ul>
 * <li>Agent：EMBEDDED / GLOBAL / PROJECT 三种</li>
 * <li>Skill：EMBEDDED / GLOBAL / PROJECT 三种</li>
 * <li>Tool：仅 EMBEDDED（内置，未来若支持用户级/项目级 Tool 可扩展）</li>
 * <li>Rule：GLOBAL / PROJECT（无内置）</li>
 * <li>YuemoMd：GLOBAL / PROJECT（无内置）</li>
 * </ul>
 * </p>
 */
public enum ResourceScope {

	// 声明顺序与优先级升序一致，便于直观阅读
	EMBEDDED("embedded", "内置", 0), GLOBAL("global", "全局级", 1), PROJECT("project", "项目级", 2);

	private final String code;

	private final String desc;

	/**
	 * 同名覆盖优先级：值越大优先级越高。合并时按优先级升序 put，高优先级覆盖低优先级。
	 */
	private final int priority;

	ResourceScope(String code, String desc, int priority) {
		this.code = code;
		this.desc = desc;
		this.priority = priority;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	/**
	 * @return 同名覆盖优先级，值越大优先级越高（EMBEDDED=0 &lt; GLOBAL=1 &lt; PROJECT=2）
	 */
	public int priority() {
		return priority;
	}

	public static ResourceScope fromCode(String code) {
		for (ResourceScope scope : values()) {
			if (scope.code.equals(code)) {
				return scope;
			}
		}
		throw new IllegalArgumentException("未知的 ResourceScope: " + code);
	}

}
