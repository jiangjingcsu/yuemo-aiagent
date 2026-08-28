package com.yuemo.ai.chat.domain.model.capability.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.AgentMode;
import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.configuration.PermissionRule;

/**
 * {@link AgentDefinition#isToolDisabled} / {@link AgentDefinition#canInvokeTool} 单元测试。
 * <p>
 * 验证"整工具 deny"与"内容级 deny"的区分语义：
 * </p>
 * <ul>
 * <li>整工具 deny（pattern 为 {@code *}）应静态移除工具（isToolDisabled=true）</li>
 * <li>内容级 deny（pattern 为具体模式，如 {@code rm -rf}）不应静态移除（isToolDisabled=false）， 交由运行时
 * {@code PermissionService} 按 input 拦截</li>
 * <li>findLast 优先级语义与 {@code PermissionEvaluator} 一致</li>
 * </ul>
 * <p>
 * 纯领域模型测试，不启动 Spring 容器。
 * </p>
 */
@DisplayName("AgentDefinition 工具权限（整工具/内容级 deny 区分）")
class AgentDefinitionTest {

	/**
	 * 构造一个带指定权限规则的 Agent 定义。
	 * <p>
	 * 通过完整构造器注入 permissions（简构构造器会硬编码空 permissions，不可用）。
	 * </p>
	 * @param id agent id
	 * @param name agent name
	 * @param description agent 描述
	 * @param systemPrompt agent 系统提示词
	 * @param permissions 权限规则列表
	 * @return 构造完成的 AgentDefinition
	 */
	private static AgentDefinition agentWith(String id, String name, String description, String systemPrompt,
			List<PermissionRule> permissions) {
		return new AgentDefinition(id, name, null, null, description, systemPrompt, permissions, 50, AgentMode.ALL,
				false, null, null, null, null, null, null, Map.of(), ResourceScope.EMBEDDED, ConfigSource.YUEMO);
	}

	private static PermissionRule rule(String permission, String pattern, PermissionEffect effect) {
		return new PermissionRule(permission, pattern, effect);
	}

	@Test
	@DisplayName("空权限列表：所有工具均可用")
	void emptyPermissionsNeverDisables() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of());
		assertThat(agent.isToolDisabled("Bash")).isFalse();
		assertThat(agent.canInvokeTool("Bash")).isTrue();
	}

	@Test
	@DisplayName("整工具 deny（pattern=*）：isToolDisabled=true，canInvokeTool=false")
	void blanketDenyDisablesTool() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("Bash", "*", PermissionEffect.DENY)));
		assertThat(agent.isToolDisabled("Bash")).isTrue();
		assertThat(agent.canInvokeTool("Bash")).isFalse();
	}

	@Test
	@DisplayName("内容级 deny（pattern=rm -rf）：不静态移除，工具仍可用")
	void contentDenyDoesNotDisableTool() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("Bash", "rm -rf*", PermissionEffect.DENY)));
		assertThat(agent.isToolDisabled("Bash")).isFalse();
		assertThat(agent.canInvokeTool("Bash")).isTrue();
	}

	@Test
	@DisplayName("permission 通配符 * 的整工具 deny：禁用所有工具")
	void wildcardPermissionDenyDisablesAllTools() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("*", "*", PermissionEffect.DENY)));
		assertThat(agent.isToolDisabled("Bash")).isTrue();
		assertThat(agent.isToolDisabled("Read")).isTrue();
	}

	@Test
	@DisplayName("findLast：先 allow 后内容级 deny，最后命中内容级 deny，不静态移除")
	void contentDenyAfterAllowKeepsToolEnabled() {
		AgentDefinition agent = agentWith("a", "a", "d", "p",
				List.of(rule("Bash", "*", PermissionEffect.ALLOW), rule("Bash", "rm -rf*", PermissionEffect.DENY)));
		// 最后一条匹配 Bash 的是内容级 deny -> 不整工具禁用
		assertThat(agent.isToolDisabled("Bash")).isFalse();
		assertThat(agent.canInvokeTool("Bash")).isTrue();
	}

	@Test
	@DisplayName("findLast：先内容级 allow 后整工具 deny，最后命中整工具 deny，静态移除")
	void blanketDenyAfterContentAllowDisablesTool() {
		AgentDefinition agent = agentWith("a", "a", "d", "p",
				List.of(rule("Bash", "ls*", PermissionEffect.ALLOW), rule("Bash", "*", PermissionEffect.DENY)));
		// 最后一条匹配 Bash 的是整工具 deny -> 静态移除
		assertThat(agent.isToolDisabled("Bash")).isTrue();
		assertThat(agent.canInvokeTool("Bash")).isFalse();
	}

	@Test
	@DisplayName("未匹配工具名的规则：不影响该工具")
	void unmatchedRuleDoesNotAffectTool() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("Read", "*", PermissionEffect.DENY)));
		assertThat(agent.isToolDisabled("Bash")).isFalse();
		assertThat(agent.canInvokeTool("Bash")).isTrue();
	}

	@Test
	@DisplayName("整工具 allow：不禁用")
	void blanketAllowNeverDisables() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("Bash", "*", PermissionEffect.ALLOW)));
		assertThat(agent.isToolDisabled("Bash")).isFalse();
		assertThat(agent.canInvokeTool("Bash")).isTrue();
	}

	@Test
	@DisplayName("blank/空 pattern 视为整工具 deny：静态移除")
	void blankPatternTreatsAsBlanketDeny() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("Bash", " ", PermissionEffect.DENY)));
		assertThat(agent.isToolDisabled("Bash")).isTrue();
	}

	@Test
	@DisplayName("canInvokeTool：空工具名返回 false")
	void canInvokeToolWithBlankNameReturnsFalse() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of());
		assertThat(agent.canInvokeTool(null)).isFalse();
		assertThat(agent.canInvokeTool(" ")).isFalse();
	}

	@Test
	@DisplayName("hasExplicitAllow：空权限列表默认拒绝（不显式 allow）")
	void emptyPermissionsNeverExplicitlyAllows() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of());
		assertThat(agent.hasExplicitAllow("Agent")).isFalse();
	}

	@Test
	@DisplayName("hasExplicitAllow：显式 ALLOW 返回 true")
	void explicitAllowReturnsTrue() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("Agent", "*", PermissionEffect.ALLOW)));
		assertThat(agent.hasExplicitAllow("Agent")).isTrue();
	}

	@Test
	@DisplayName("hasExplicitAllow：显式 DENY 返回 false")
	void explicitDenyReturnsFalse() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("Agent", "*", PermissionEffect.DENY)));
		assertThat(agent.hasExplicitAllow("Agent")).isFalse();
	}

	@Test
	@DisplayName("hasExplicitAllow：未匹配工具名的规则不影响该工具")
	void unmatchedRuleDoesNotAffectExplicitAllow() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of(rule("Read", "*", PermissionEffect.ALLOW)));
		assertThat(agent.hasExplicitAllow("Agent")).isFalse();
	}

	@Test
	@DisplayName("hasExplicitAllow：findLast 最后一条匹配规则决定结果")
	void findLastRuleDecidesExplicitAllow() {
		// 最后一条匹配 Agent 的是 DENY -> 拒绝
		AgentDefinition denyLast = agentWith("a", "a", "d", "p",
				List.of(rule("Agent", "*", PermissionEffect.ALLOW), rule("Agent", "*", PermissionEffect.DENY)));
		assertThat(denyLast.hasExplicitAllow("Agent")).isFalse();
		// 最后一条匹配 Agent 的是 ALLOW -> 放行
		AgentDefinition allowLast = agentWith("a", "a", "d", "p",
				List.of(rule("Agent", "*", PermissionEffect.DENY), rule("Agent", "*", PermissionEffect.ALLOW)));
		assertThat(allowLast.hasExplicitAllow("Agent")).isTrue();
	}

	@Test
	@DisplayName("hasExplicitAllow：空工具名返回 false")
	void hasExplicitAllowWithBlankNameReturnsFalse() {
		AgentDefinition agent = agentWith("a", "a", "d", "p", List.of());
		assertThat(agent.hasExplicitAllow(null)).isFalse();
		assertThat(agent.hasExplicitAllow(" ")).isFalse();
	}

}