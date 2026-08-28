package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ToolOutput} 在 Jackson 3.x 下的序列化契约测试。
 * <p>
 * 验证通过 {@link ToolResult#structured} 序列化时，Jackson 3.x 是否能正确应用
 * {@link com.fasterxml.jackson.annotation.JsonTypeInfo} 注入 {@code kind} 判别字段， 以及反序列化时通过
 * {@link SimpleModule#registerSubtypes} 注册的子类型映射还原具体子类。
 * </p>
 */
class ToolOutputJackson3SerializationTest {

	/**
	 * 测试用 ObjectMapper，模拟生产环境 JacksonConfig 注册的 ToolOutput 子类型映射。
	 * <p>
	 * 生产环境通过
	 * {@link com.yuemo.ai.chat.infrastructure.config.JacksonConfig#toolOutputSubtypesCustomizer}
	 * 注册子类型，单元测试用裸 ObjectMapper 需手动注册相同的子类型，否则 Jackson 不知道 {@code kind=read} →
	 * {@link ReadOutput} 的映射，反序列化时会抛 {@code InvalidTypeIdException}。
	 * </p>
	 * <p>
	 * Jackson 3.x ObjectMapper 不可变，通过 {@link SimpleModule#registerSubtypes(Class...)} +
	 * {@link JsonMapper.Builder#addModule} 注册子类型。
	 * </p>
	 */
	private final ObjectMapper mapper = buildMapperWithToolOutputSubtypes();

	private static ObjectMapper buildMapperWithToolOutputSubtypes() {
		SimpleModule module = new SimpleModule("ToolOutputSubtypes");
		module.registerSubtypes(ReadOutput.class, WriteOutput.class, EditOutput.class, GrepOutput.class,
				GlobOutput.class, ShellOutput.class, WebFetchOutput.class, WebSearchOutput.class, TodoOutput.class,
				WorkflowOutput.class, InvokeAgentOutput.class, ReportOutput.class);
		return JsonMapper.builder().addModule(module).build();
	}

	@Test
	@DisplayName("ReadOutput 直接序列化：Jackson 3.x 输出 kind=read")
	void readOutputDirectSerializeWithJackson3() throws Exception {
		String json = mapper.writeValueAsString(new ReadOutput("/tmp/a.txt"));

		assertThat(json).contains("\"kind\":\"read\"").contains("\"filePath\":\"/tmp/a.txt\"");
	}

	@Test
	@DisplayName("WebSearchOutput 直接序列化：Jackson 3.x 输出 kind=websearch")
	void webSearchOutputDirectSerializeWithJackson3() throws Exception {
		String json = mapper.writeValueAsString(new WebSearchOutput("query", WebSearchProviderType.MEGA, List.of()));

		assertThat(json).contains("\"kind\":\"websearch\"");
	}

	@Test
	@DisplayName("ToolResult.structured 序列化：Jackson 3.x 注入 kind 字段")
	void toolResultStructuredSerializeWithJackson3() throws Exception {
		ToolResult toolResult = new ToolResult(new ReadOutput("/tmp/a.txt"), List.of(), List.of());

		String json = mapper.writeValueAsString(toolResult);

		assertThat(json).contains("\"kind\":\"read\"").contains("\"filePath\":\"/tmp/a.txt\"");
	}

	@Test
	@DisplayName("ToolResult 反序列化：通过 kind 识别具体子类 ReadOutput")
	void toolResultDeserializeWithKind() throws Exception {
		String json = """
				{"structured":{"kind":"read","filePath":"/tmp/a.txt"},"content":[],"outputPaths":[]}
				""";

		ToolResult result = mapper.readValue(json, ToolResult.class);

		assertThat(result.structured()).isInstanceOf(ReadOutput.class);
		assertThat(((ReadOutput) result.structured()).filePath()).isEqualTo("/tmp/a.txt");
	}

}
