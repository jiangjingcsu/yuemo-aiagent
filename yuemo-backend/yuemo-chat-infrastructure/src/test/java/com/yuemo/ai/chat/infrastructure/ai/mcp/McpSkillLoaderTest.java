package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceContent;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceInfo;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolsChanged;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.port.registry.McpRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * evolve-mcp-tool-integration spec Task 13（MCP Skills 加载）的单元测试。
 *
 * <p>
 * 覆盖范围：
 * </p>
 * <ul>
 * <li>{@link McpRegistry#listSkillResources(String)}：过滤 {@code skill://} 资源（实际由
 * {@link YuemoMcpClientManager} 实现，本测试通过 mock 验证 McpSkillLoader 的消费契约）</li>
 * <li>{@link McpSkillLoader}：读取 skill:// 资源内容 + 解析 frontmatter + 构造 SkillDefinition</li>
 * <li>工具名命名约定：{@code mcp__{server}__{skillname}}</li>
 * <li>{@link McpToolsChanged} 事件触发缓存失效：下次访问重新加载</li>
 * <li>server 不暴露 skill:// 资源时返回空列表</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：不启动 Spring，直接 new {@link McpSkillLoader} + mock {@link McpRegistry}。 通过
 * {@link McpSkillLoader#cacheSnapshot()} 验证缓存失效行为。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("MCP Skills 加载（Task 13）")
class McpSkillLoaderTest {

	@Mock
	private McpRegistry mcpRegistry;

	private McpSkillLoader loader;

	@BeforeEach
	void setUp() {
		loader = new McpSkillLoader(mcpRegistry);
	}

	/** 构造一个 stdio 本地 server 配置（测试用） */
	private static McpServerConfig localServer(String name) {
		return new McpServerConfig.Local(name, List.of("cmd"), null, Map.of(), true, null);
	}

	/** 构造一个 skill 资源元信息 */
	private static McpResourceInfo skillResource(String uri, String name, String serverName) {
		return new McpResourceInfo(uri, name, null, null, "text/markdown", serverName);
	}

	/** 构造一个非 skill 资源（如 file://） */
	private static McpResourceInfo fileResource(String uri, String name, String serverName) {
		return new McpResourceInfo(uri, name, null, null, "text/plain", serverName);
	}

	/** 构造带 frontmatter 的 markdown 内容 */
	private static String skillContent(String name, String description, String body) {
		return """
				---
				name: %s
				description: %s
				---

				%s
				""".formatted(name, description, body);
	}

	@Nested
	@DisplayName("listAll: 加载所有 server 的 MCP Skills")
	class ListAllTest {

		@Test
		@DisplayName("server 暴露 skill:// 资源时加载为 SkillDefinition")
		void shouldLoadSkillResourcesAsDefinitions() {
			McpServerConfig server = localServer("github");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("github")).thenReturn(List.of( //
					skillResource("skill://create-pr", "create-pr", "github"), //
					skillResource("skill://review", "review", "github")));
			when(mcpRegistry.readResource(eq("github"), eq("skill://create-pr")))
				.thenReturn(Optional.of(new McpResourceContent("skill://create-pr", "text/markdown",
						skillContent("create-pr", "创建 PR 的步骤指引", "1. 切分支\n2. 提交\n3. 推送"), null)));
			when(mcpRegistry.readResource(eq("github"), eq("skill://review")))
				.thenReturn(Optional.of(new McpResourceContent("skill://review", "text/markdown",
						skillContent("review", "代码审查指引", "按文件逐行检查"), null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).hasSize(2);
			assertThat(skills).extracting(SkillDefinition::name)
				.containsExactlyInAnyOrder("mcp__github__create-pr", "mcp__github__review");
			assertThat(skills).extracting(SkillDefinition::description)
				.containsExactlyInAnyOrder("创建 PR 的步骤指引", "代码审查指引");
			// content 已去除 frontmatter
			assertThat(skills).allSatisfy(s -> assertThat(s.content()).doesNotStartWith("---"));
			// source 用 EMBEDDED（与内置 Skill 行为一致，见 McpSkillLoader 类注释）
			assertThat(skills).allSatisfy(s -> assertThat(s.source()).isEqualTo(ResourceScope.EMBEDDED));
			// skillPath 为 null（MCP Skill 无文件路径）
			assertThat(skills).allSatisfy(s -> assertThat(s.skillPath()).isNull());
		}

		@Test
		@DisplayName("工具名遵循 mcp__{server}__{skillname} 命名约定（与 McpToolInfo.prefixedName 一致）")
		void shouldFollowPrefixedNameConvention() {
			McpServerConfig server = localServer("my-server");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("my-server"))
				.thenReturn(List.of(skillResource("skill://deploy", "deploy", "my-server")));
			when(mcpRegistry.readResource(eq("my-server"), eq("skill://deploy")))
				.thenReturn(Optional.of(new McpResourceContent("skill://deploy", "text/markdown",
						skillContent("deploy", "部署指引", "执行 deploy.sh"), null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).hasSize(1);
			// server 名含连字符，sanitize 后变成下划线
			assertThat(skills.get(0).name()).isEqualTo("mcp__my_server__deploy");
		}

		@Test
		@DisplayName("server 不暴露 skill:// 资源时返回空列表")
		void shouldReturnEmptyWhenNoSkillResources() {
			McpServerConfig server = localServer("empty-server");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("empty-server")).thenReturn(List.of());

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).isEmpty();
		}

		@Test
		@DisplayName("无已注册 server 时返回空列表")
		void shouldReturnEmptyWhenNoServers() {
			when(mcpRegistry.listServers()).thenReturn(List.of());

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).isEmpty();
		}

		@Test
		@DisplayName("多个 server 的 MCP Skills 合并返回")
		void shouldMergeSkillsFromMultipleServers() {
			McpServerConfig serverA = localServer("serverA");
			McpServerConfig serverB = localServer("serverB");
			when(mcpRegistry.listServers()).thenReturn(List.of(serverA, serverB));
			when(mcpRegistry.listSkillResources("serverA"))
				.thenReturn(List.of(skillResource("skill://a1", "a1", "serverA")));
			when(mcpRegistry.listSkillResources("serverB"))
				.thenReturn(List.of(skillResource("skill://b1", "b1", "serverB")));
			when(mcpRegistry.readResource(eq("serverA"), eq("skill://a1")))
				.thenReturn(Optional.of(new McpResourceContent("skill://a1", "text/markdown",
						skillContent("a1", "serverA 的 skill", "内容 A"), null)));
			when(mcpRegistry.readResource(eq("serverB"), eq("skill://b1")))
				.thenReturn(Optional.of(new McpResourceContent("skill://b1", "text/markdown",
						skillContent("b1", "serverB 的 skill", "内容 B"), null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).hasSize(2);
			assertThat(skills).extracting(SkillDefinition::name)
				.containsExactlyInAnyOrder("mcp__serverA__a1", "mcp__serverB__b1");
		}

		@Test
		@DisplayName("listSkillResources 过滤 skill:// 资源（验证 mock 契约：只收到 skill:// 资源）")
		void listSkillResourcesShouldFilterSkillUriOnly() {
			// 本测试验证 McpSkillLoader 调用的是 mcpRegistry.listSkillResources（已过滤），
			// 而非 mcpRegistry.listResources（未过滤）。即便 mock 返回混合 uri，McpSkillLoader
			// 也只处理收到的列表。
			// 实际过滤逻辑在 YuemoMcpClientManager.listSkillResources 中实现，由其单测覆盖。
			McpServerConfig server = localServer("mixed");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			// 模拟 listSkillResources 已正确过滤：只返回 skill:// 资源
			when(mcpRegistry.listSkillResources("mixed"))
				.thenReturn(List.of(skillResource("skill://valid", "valid", "mixed")));
			when(mcpRegistry.readResource(eq("mixed"), eq("skill://valid")))
				.thenReturn(Optional.of(new McpResourceContent("skill://valid", "text/markdown",
						skillContent("valid", "有效 skill", "内容"), null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).hasSize(1);
			assertThat(skills.get(0).name()).isEqualTo("mcp__mixed__valid");
		}

	}

	@Nested
	@DisplayName("findByName: 按完整工具名查找")
	class FindByNameTest {

		@Test
		@DisplayName("按完整名 mcp__server__skill 查找命中")
		void shouldFindByName() {
			McpServerConfig server = localServer("github");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("github"))
				.thenReturn(List.of(skillResource("skill://create-pr", "create-pr", "github")));
			when(mcpRegistry.readResource(eq("github"), eq("skill://create-pr")))
				.thenReturn(Optional.of(new McpResourceContent("skill://create-pr", "text/markdown",
						skillContent("create-pr", "创建 PR", "步骤"), null)));

			Optional<SkillDefinition> found = loader.findByName("mcp__github__create-pr");

			assertThat(found).isPresent();
			assertThat(found.get().name()).isEqualTo("mcp__github__create-pr");
			assertThat(found.get().description()).isEqualTo("创建 PR");
		}

		@Test
		@DisplayName("按未知名查找返回 empty")
		void shouldReturnEmptyWhenNameNotFound() {
			McpServerConfig server = localServer("github");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("github")).thenReturn(List.of());

			Optional<SkillDefinition> found = loader.findByName("mcp__github__nonexistent");

			assertThat(found).isEmpty();
		}

		@Test
		@DisplayName("name 为 null 或空时返回 empty")
		void shouldReturnEmptyWhenNameIsBlank() {
			assertThat(loader.findByName(null)).isEmpty();
			assertThat(loader.findByName("")).isEmpty();
			assertThat(loader.findByName("  ")).isEmpty();
		}

	}

	@Nested
	@DisplayName("frontmatter 解析")
	class FrontmatterParseTest {

		@Test
		@DisplayName("资源内容缺少 frontmatter 时跳过（返回空列表）")
		void shouldSkipResourceWithoutFrontmatter() {
			McpServerConfig server = localServer("no-fm");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("no-fm"))
				.thenReturn(List.of(skillResource("skill://no-fm", "no-fm", "no-fm")));
			when(mcpRegistry.readResource(eq("no-fm"), eq("skill://no-fm"))).thenReturn(Optional
				.of(new McpResourceContent("skill://no-fm", "text/markdown", "这是没有 frontmatter 的纯文本内容", null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).isEmpty();
		}

		@Test
		@DisplayName("frontmatter 缺少 name 字段时跳过")
		void shouldSkipWhenNameMissing() {
			McpServerConfig server = localServer("no-name");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("no-name"))
				.thenReturn(List.of(skillResource("skill://no-name", "no-name", "no-name")));
			String content = """
					---
					description: 缺少 name 的 skill
					---

					正文
					""";
			when(mcpRegistry.readResource(eq("no-name"), eq("skill://no-name")))
				.thenReturn(Optional.of(new McpResourceContent("skill://no-name", "text/markdown", content, null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).isEmpty();
		}

		@Test
		@DisplayName("frontmatter 缺少 description 字段时跳过")
		void shouldSkipWhenDescriptionMissing() {
			McpServerConfig server = localServer("no-desc");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("no-desc"))
				.thenReturn(List.of(skillResource("skill://no-desc", "no-desc", "no-desc")));
			String content = """
					---
					name: no-desc
					---

					正文
					""";
			when(mcpRegistry.readResource(eq("no-desc"), eq("skill://no-desc")))
				.thenReturn(Optional.of(new McpResourceContent("skill://no-desc", "text/markdown", content, null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).isEmpty();
		}

		@Test
		@DisplayName("资源读取失败（返回 empty）时跳过")
		void shouldSkipWhenReadResourceReturnsEmpty() {
			McpServerConfig server = localServer("read-fail");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("read-fail"))
				.thenReturn(List.of(skillResource("skill://read-fail", "read-fail", "read-fail")));
			when(mcpRegistry.readResource(eq("read-fail"), eq("skill://read-fail"))).thenReturn(Optional.empty());

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).isEmpty();
		}

		@Test
		@DisplayName("资源内容为空文本时跳过")
		void shouldSkipWhenContentBlank() {
			McpServerConfig server = localServer("blank");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("blank"))
				.thenReturn(List.of(skillResource("skill://blank", "blank", "blank")));
			when(mcpRegistry.readResource(eq("blank"), eq("skill://blank")))
				.thenReturn(Optional.of(new McpResourceContent("skill://blank", "text/markdown", "  ", null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).isEmpty();
		}

		@Test
		@DisplayName("content 字段为正文（已去除 frontmatter）")
		void shouldExtractBodyAsContent() {
			McpServerConfig server = localServer("body");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("body"))
				.thenReturn(List.of(skillResource("skill://body", "body", "body")));
			String content = """
					---
					name: body
					description: 测试正文提取
					---

					## 步骤
					1. 第一步
					2. 第二步
					""";
			when(mcpRegistry.readResource(eq("body"), eq("skill://body")))
				.thenReturn(Optional.of(new McpResourceContent("skill://body", "text/markdown", content, null)));

			List<SkillDefinition> skills = loader.listAll();

			assertThat(skills).hasSize(1);
			SkillDefinition skill = skills.get(0);
			assertThat(skill.content()).doesNotStartWith("---");
			assertThat(skill.content()).contains("## 步骤");
			assertThat(skill.content()).contains("第一步");
		}

	}

	@Nested
	@DisplayName("McpToolsChanged 事件触发缓存失效")
	class CacheInvalidationTest {

		@Test
		@DisplayName("事件触发后下次 listAll 重新加载（mcpRegistry 被调用 2 次）")
		void shouldReloadAfterEvent() {
			McpServerConfig server = localServer("github");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("github"))
				.thenReturn(List.of(skillResource("skill://create-pr", "create-pr", "github")));
			when(mcpRegistry.readResource(eq("github"), eq("skill://create-pr")))
				.thenReturn(Optional.of(new McpResourceContent("skill://create-pr", "text/markdown",
						skillContent("create-pr", "创建 PR", "步骤"), null)));

			// 第一次访问：触发加载，缓存命中
			List<SkillDefinition> firstCall = loader.listAll();
			assertThat(firstCall).hasSize(1);
			assertThat(loader.cacheSnapshot()).containsKey("github");

			// 触发事件：失效 github server 的缓存
			loader.onToolsChanged(new McpToolsChanged("github", Instant.now()));
			assertThat(loader.cacheSnapshot()).doesNotContainKey("github");

			// 第二次访问：重新加载（listSkillResources 应被调用 2 次）
			List<SkillDefinition> secondCall = loader.listAll();
			assertThat(secondCall).hasSize(1);
			verify(mcpRegistry, times(2)).listSkillResources("github");
		}

		@Test
		@DisplayName("事件只失效对应 server 的缓存（其他 server 缓存保留）")
		void shouldOnlyInvalidateTargetServer() {
			McpServerConfig serverA = localServer("serverA");
			McpServerConfig serverB = localServer("serverB");
			when(mcpRegistry.listServers()).thenReturn(List.of(serverA, serverB));
			when(mcpRegistry.listSkillResources("serverA"))
				.thenReturn(List.of(skillResource("skill://a1", "a1", "serverA")));
			when(mcpRegistry.listSkillResources("serverB"))
				.thenReturn(List.of(skillResource("skill://b1", "b1", "serverB")));
			when(mcpRegistry.readResource(eq("serverA"), eq("skill://a1")))
				.thenReturn(Optional.of(new McpResourceContent("skill://a1", "text/markdown",
						skillContent("a1", "A skill", "内容 A"), null)));
			when(mcpRegistry.readResource(eq("serverB"), eq("skill://b1")))
				.thenReturn(Optional.of(new McpResourceContent("skill://b1", "text/markdown",
						skillContent("b1", "B skill", "内容 B"), null)));

			// 第一次访问：两个 server 都缓存
			loader.listAll();
			assertThat(loader.cacheSnapshot()).containsKeys("serverA", "serverB");

			// 触发 serverA 的事件：只失效 serverA
			loader.onToolsChanged(new McpToolsChanged("serverA", Instant.now()));
			assertThat(loader.cacheSnapshot()).doesNotContainKey("serverA");
			assertThat(loader.cacheSnapshot()).containsKey("serverB");

			// 第二次访问：serverA 重新加载（2 次），serverB 用缓存（1 次）
			loader.listAll();
			verify(mcpRegistry, times(2)).listSkillResources("serverA");
			verify(mcpRegistry, times(1)).listSkillResources("serverB");
		}

		@Test
		@DisplayName("未触发事件时缓存命中（mcpRegistry 只调用 1 次）")
		void shouldUseCacheWhenNoEvent() {
			McpServerConfig server = localServer("github");
			when(mcpRegistry.listServers()).thenReturn(List.of(server));
			when(mcpRegistry.listSkillResources("github"))
				.thenReturn(List.of(skillResource("skill://create-pr", "create-pr", "github")));
			when(mcpRegistry.readResource(eq("github"), eq("skill://create-pr")))
				.thenReturn(Optional.of(new McpResourceContent("skill://create-pr", "text/markdown",
						skillContent("create-pr", "创建 PR", "步骤"), null)));

			// 第一次访问：触发加载
			loader.listAll();
			// 第二次访问：用缓存，不再调 listSkillResources
			loader.listAll();

			verify(mcpRegistry, times(1)).listSkillResources("github");
		}

	}

}
