package com.yuemo.ai.chat.infrastructure.config;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.yuemo.ai.chat.domain.model.session.identity.AssistantMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.session.identity.Identifier;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.infrastructure.ai.mcp.McpToolOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.EditOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.GlobOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.GrepOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.InvokeAgentOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ReadOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ReportOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ShellOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.TodoOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WebFetchOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WebSearchOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WorkflowOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WriteOutput;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.KeyDeserializer;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * Jackson 全局配置。
 *
 * <p>
 * 包含两项配置：
 * </p>
 * <ul>
 * <li>{@link Instant} 自定义时间格式：{@code yyyy-MM-dd'T'HH:mm:ss.SSS}（东八区，无时区后缀，毫秒精度）</li>
 * <li>{@link ToolOutput} 子类型注册：让 Jackson 通过 {@code @JsonTypeInfo(kind)} 反序列化具体子类</li>
 * </ul>
 *
 * <p>
 * <b>影响范围</b>：所有使用全局 {@code ObjectMapper} 的场景统一生效——
 * <ul>
 * <li>jsonl 持久化：{@code .events.jsonl} 每行事件的 {@code timestamp}
 * 字段、{@code ToolResult.structured} 字段</li>
 * <li>jsonl 持久化：{@code .meta.json} 中 {@code timestamps.createdAt} /
 * {@code timestamps.updatedAt}</li>
 * <li>SSE 推送：前端接收的 EventEnvelope 中所有 Instant 字段、ToolSuccess.result.structured 字段</li>
 * </ul>
 *
 * <p>
 * <b>Instant 格式与兼容性</b>：序列化固定输出毫秒精度（{@code 2026-07-18T01:50:33.123}）； 反序列化用可选毫秒
 * {@code [.SSS]} 兼容无毫秒的旧格式。旧 ISO 8601 格式（{@code 2026-07-18T01:50:33.154249200Z}）的
 * jsonl/meta 文件仍需删除后由新写入产生新格式。
 * </p>
 *
 * <p>
 * <b>ToolOutput 子类型注册动机</b>：{@code ToolResult.structured} 字段声明为域层接口
 * {@code ToolStructuredOutput}（标注 {@code @JsonTypeInfo})。 但域层接口不能依赖 infrastructure
 * 层子类（{@code ReadOutput}/{@code WriteOutput} 等），无法用 {@code @JsonSubTypes} 显式注册。 通过本配置在
 * ObjectMapper 构建期注册子类型映射，让 Jackson 知道 {@code kind=read} → {@link ReadOutput}， 反序列化 jsonl
 * 时通过 {@code kind} 字段还原具体子类。
 * </p>
 */
@Configuration
public class JacksonConfig {

	/**
	 * 时间格式：{@code yyyy-MM-dd'T'HH:mm:ss.SSS}，东八区（Asia/Shanghai +08:00）。
	 * <p>
	 * ponytail: 带毫秒精度，否则 ReasoningStarted/ReasoningEnded 同秒内完成时前端计算耗时为 0ms。 反序列化用可选毫秒
	 * {@code [.SSS]} 兼容无毫秒的旧格式，序列化固定输出毫秒。
	 * </p>
	 */
	private static final DateTimeFormatter INSTANT_FORMATTER = DateTimeFormatter
		.ofPattern("yyyy-MM-dd'T'HH:mm:ss[.SSS]")
		.withZone(ZoneOffset.ofHours(8));

	/**
	 * 注册 Instant 自定义序列化/反序列化模块，覆盖 JavaTimeModule 默认 ISO 8601 行为。
	 * @return Spring Boot 4 Jackson 3.x 全局 customizer
	 */
	@Bean
	public JsonMapperBuilderCustomizer instantFormatCustomizer() {
		SimpleModule instantModule = new SimpleModule("YuemoInstantFormat");
		instantModule.addSerializer(Instant.class, new InstantToStringSerializer());
		instantModule.addDeserializer(Instant.class, new StringToInstantDeserializer());
		return builder -> builder.addModule(instantModule);
	}

	/**
	 * 注册 {@link ToolOutput} 所有子类到 ObjectMapper，让 Jackson 通过 {@code @JsonTypeInfo(kind)}
	 * 反序列化具体子类。
	 * <p>
	 * 域层接口 {@code ToolStructuredOutput} 不能依赖 infrastructure 层子类， 无法用
	 * {@code @JsonSubTypes} 显式注册。通过 {@link SimpleModule#registerSubtypes(Class...)} 在
	 * ObjectMapper 构建期注册，子类上的 {@code @JsonTypeName} 注解提供 {@code kind} 值映射。
	 * </p>
	 * @return Spring Boot 4 Jackson 3.x 全局 customizer
	 */
	@Bean
	public JsonMapperBuilderCustomizer toolOutputSubtypesCustomizer() {
		SimpleModule module = new SimpleModule("ToolOutputSubtypes");
		module.registerSubtypes(ReadOutput.class, WriteOutput.class, EditOutput.class, GrepOutput.class,
				GlobOutput.class, ShellOutput.class, WebFetchOutput.class, WebSearchOutput.class, TodoOutput.class,
				WorkflowOutput.class, InvokeAgentOutput.class, ReportOutput.class, McpToolOutput.class);
		return builder -> builder.addModule(module);
	}

	/**
	 * 注册所有 {@link Identifier} 子类型的 Map key 反序列化器。
	 * <p>
	 * 值对象作为普通字段时，{@code @JsonValue} + {@code @JsonCreator} 已处理序列化/反序列化。 但作为 {@code Map} 的
	 * key 时，Jackson 使用独立的 {@link KeyDeserializer} 路径，需要显式注册。 例如
	 * {@code Map<TurnId, TurnUsage>}、{@code Map<StepId, StepUsage>} 等持久化到 meta.json 的结构。
	 * </p>
	 * <p>
	 * Map key 序列化无需额外配置 —— Jackson 默认调用 {@code key.toString()}，所有 Identifier 值对象的
	 * {@code toString()} 返回 branded string。
	 * </p>
	 * @return Spring Boot 4 Jackson 3.x 全局 customizer
	 */
	@Bean
	public JsonMapperBuilderCustomizer identifierKeyDeserializerCustomizer() {
		SimpleModule module = new SimpleModule("IdentifierKeyDeserializers");
		addKeyDeserializer(module, SessionId.class, SessionId::of);
		addKeyDeserializer(module, TurnId.class, TurnId::of);
		addKeyDeserializer(module, PromptMessageId.class, PromptMessageId::of);
		addKeyDeserializer(module, AssistantMessageId.class, AssistantMessageId::of);
		addKeyDeserializer(module, CompactionId.class, CompactionId::of);
		addKeyDeserializer(module, StepId.class, StepId::of);
		addKeyDeserializer(module, EventId.class, EventId::of);
		addKeyDeserializer(module, ReasoningId.class, ReasoningId::of);
		addKeyDeserializer(module, TextId.class, TextId::of);
		return builder -> builder.addModule(module);
	}

	/** 注册单个 Identifier 子类型的 Map key 反序列化器 */
	private static <T extends Identifier> void addKeyDeserializer(SimpleModule module, Class<T> type,
			Function<String, T> factory) {
		module.addKeyDeserializer(type, new KeyDeserializer() {
			@Override
			public Object deserializeKey(String key, DeserializationContext ctxt) {
				return (key == null || key.isEmpty()) ? null : factory.apply(key);
			}
		});
	}

	/** {@link Instant} → {@code yyyy-MM-dd'T'HH:mm:ss}（东八区）字符串 */
	private static final class InstantToStringSerializer extends ValueSerializer<Instant> {

		@Override
		public void serialize(Instant value, JsonGenerator gen, SerializationContext ctxt) throws JacksonException {
			gen.writeString(INSTANT_FORMATTER.format(value));
		}

	}

	/** {@code yyyy-MM-dd'T'HH:mm:ss}（东八区）字符串 → {@link Instant} */
	private static final class StringToInstantDeserializer extends ValueDeserializer<Instant> {

		@Override
		public Instant deserialize(JsonParser p, DeserializationContext ctxt) throws JacksonException {
			String text = p.getString();
			if (text == null || text.isEmpty()) {
				return null;
			}
			return Instant.from(INSTANT_FORMATTER.parse(text));
		}

	}

}
