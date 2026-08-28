package com.yuemo.ai.chat.infrastructure.persistence.mapper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.SessionEventTypeRegistry;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import org.springframework.stereotype.Component;

/**
 * SessionEvent 序列化/反序列化映射器。
 * <p>
 * 处理 32 种 SessionEvent 子类型的多态 JSON 序列化。采用嵌套 envelope 格式（id + type + data + seq +
 * workspaceId）， 不在 domain 层添加 Jackson 注解，保持 domain 层干净。
 * </p>
 * <p>
 * 持久化格式（每行一个 JSON 对象，与 SSE 推送格式完全一致）：
 * </p>
 * <pre>
 * {"id":"evt_xxx","type":"session.next.text.delta","data":{"sessionId":"ses_xxx","stepId":"msg_xxx","textId":"txt_xxx","delta":"hello","timestamp":"2026-07-14T10:00:00Z"},"seq":1,"workspaceId":null}
 * </pre>
 * <p>
 * id 字段用于 after cursor 重连（loadEventsAfter）。 type 字段用于多态反序列化（查 Registry 拿 Class）。 seq 字段为
 * durable 事件在会话内单调递增的序号（live-only 事件 seq 缺失）。
 * </p>
 * <p>
 * ponytail: 序列化直接用 objectMapper.writeValueAsString(envelope)，反序列化手动解析—— 先读 type 查
 * Registry 拿 Class，再 treeToValue 反序列化 data 字段。事件类型映射由 {@link SessionEventTypeRegistry}
 * 通过反射扫描 sealed permits 自动建立， 本类无需手动注册，新增事件类型零修改。
 * </p>
 */
@Component
public class SessionEventMapper {

	private final ObjectMapper objectMapper;

	public SessionEventMapper(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	/**
	 * 序列化 EventEnvelope 为 jsonl 行字符串（嵌套结构）。
	 * <p>
	 * 直接序列化整个 Envelope，data 字段作为 SessionEvent 子类型序列化为嵌套 JSON 对象。 与 SSE 推送格式完全一致。
	 * </p>
	 * @param envelope 事件信封
	 * @return JSON 行字符串（嵌套结构：id + type + data + durable + workspaceId）
	 */
	public String toLine(EventEnvelope envelope) {
		try {
			return objectMapper.writeValueAsString(envelope);
		}
		catch (Exception e) {
			throw new IllegalStateException("序列化事件信封失败: " + envelope.type(), e);
		}
	}

	/**
	 * 从 jsonl 行字符串中提取 seq。 用于 Application 层恢复 sessionSeqs 计数器。
	 * @param line JSON 行字符串
	 * @return seq 值，不存在或为 null 时返回 0
	 */
	public long extractSeq(String line) {
		try {
			JsonNode node = objectMapper.readTree(line);
			JsonNode seqNode = node.get("seq");
			return seqNode != null && !seqNode.isNull() ? seqNode.asLong() : 0L;
		}
		catch (Exception e) {
			throw new IllegalStateException("提取 seq 失败: " + line, e);
		}
	}

	/**
	 * 从 jsonl 行字符串构造 EventEnvelope（嵌套结构反序列化）。
	 * <p>
	 * 用于 SSE 历史回放——读取持久化的 jsonl 行，反序列化为完整 EventEnvelope。 通过信封层 type 查
	 * {@link SessionEventTypeRegistry#classOf(String)} 拿 Class， 再用 Jackson 反序列化 data 字段。
	 * </p>
	 * @param line JSON 行字符串（嵌套结构）
	 * @return EventEnvelope（seq 为真实值）
	 */
	public EventEnvelope toEnvelopeFromLine(String line) {
		try {
			JsonNode node = objectMapper.readTree(line);
			EventId eventId = EventId.of(node.get("id").asString());
			String type = node.get("type").asString();
			Class<? extends SessionEvent> clazz = SessionEventTypeRegistry.classOf(type);
			SessionEvent event = objectMapper.treeToValue(node.get("data"), clazz);
			Long seq = null;
			JsonNode seqNode = node.get("seq");
			if (seqNode != null && !seqNode.isNull()) {
				seq = seqNode.asLong();
			}
			return new EventEnvelope(eventId, type, event, seq, null);
		}
		catch (Exception e) {
			throw new IllegalStateException("从行构造 envelope 失败: " + line, e);
		}
	}

	/**
	 * 从 jsonl 行字符串中提取字符串字段值。
	 * <p>
	 * 用于 EventStore 的按字段过滤（如 turnId/stepId/messageId）， 不需要完整反序列化为 SessionEvent，开销低。
	 * </p>
	 * <p>
	 * 查找顺序：先查信封层（id/type/seq/workspaceId），再查 data 内部（事件字段如 sessionId/turnId/stepId）。
	 * 这样既能提取信封层字段（如 type），也能提取事件字段（如 turnId）。
	 * </p>
	 * @param line JSON 行字符串
	 * @param fieldName 字段名
	 * @return 字段值；字段不存在或为 null 时返回 null
	 */
	public String extractStringField(String line, String fieldName) {
		try {
			JsonNode node = objectMapper.readTree(line);
			// 先查信封层（id/type/seq/workspaceId）
			JsonNode field = node.get(fieldName);
			if (field == null || field.isNull()) {
				// 再查 data 内部（事件字段）
				JsonNode dataNode = node.get("data");
				if (dataNode != null && !dataNode.isNull()) {
					field = dataNode.get(fieldName);
				}
			}
			return (field != null && !field.isNull()) ? field.asString() : null;
		}
		catch (Exception e) {
			throw new IllegalStateException("提取字段失败: " + fieldName + " line=" + line, e);
		}
	}

	/**
	 * 替换 jsonl 行字符串中的 seq 字段（version 重排用）。
	 * <p>
	 * 用于 EventStore 删除某些行后，剩余行的 version 需要从 1 重新连续编号。 仅修改 seq 字段，其他字段保持不变。
	 * </p>
	 * @param line 原始 JSON 行字符串
	 * @param newSeq 新的 seq 值
	 * @return 替换 seq 后的 JSON 行字符串
	 */
	public String replaceSeq(String line, long newSeq) {
		try {
			JsonNode node = objectMapper.readTree(line);
			if (node.has("seq") && !node.get("seq").isNull()) {
				((ObjectNode) node).put("seq", newSeq);
			}
			return objectMapper.writeValueAsString(node);
		}
		catch (Exception e) {
			throw new IllegalStateException("替换 seq 失败: newSeq=" + newSeq + " line=" + line, e);
		}
	}

}
