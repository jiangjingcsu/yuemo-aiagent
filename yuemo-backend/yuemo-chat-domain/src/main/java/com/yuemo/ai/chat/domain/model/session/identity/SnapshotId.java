package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 文件快照 ID 值对象 —— 标识一次文件快照（用于 rollback）。
 * <p>
 * 与其他 {@link Identifier} 子类一致，注册前缀 "snap_" 并做前缀校验，格式为 "snap_" + {@link OrderedId}。 统一
 * branded 风格，便于日志定位与前端态识别。
 * </p>
 *
 * @param value ID 字符串，以 "snap_" 前缀
 */
public record SnapshotId(@JsonValue String value) implements Identifier {

	/** 文件快照 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("snap_", "文件快照"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public SnapshotId {
		DEF.validate(value);
	}

	/** 创建新的文件快照 ID */
	public static SnapshotId create() {
		return new SnapshotId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造文件快照 ID（用于反序列化） */
	@JsonCreator
	public static SnapshotId of(String value) {
		return new SnapshotId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
