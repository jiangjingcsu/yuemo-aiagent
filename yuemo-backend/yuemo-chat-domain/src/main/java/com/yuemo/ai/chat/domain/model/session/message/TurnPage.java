package com.yuemo.ai.chat.domain.model.session.message;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * Turn 分页结果值对象。
 * <p>
 * {@code SessionProjector.paginateTurns} 的返回值，封装按 turn 聚合后的分页切片与下一页游标。 应用层据此装配对外契约
 * {@code TurnListResult}（薄包装），保持 domain 不依赖 application。
 * </p>
 *
 * <p>
 * turn=message 模型：一个 turn = 同 turnId 的所有 SessionMessage 聚合，包含：
 * </p>
 * <ul>
 * <li>0~1 条 {@link UserMessage}（id = turnId，普通 turn 触发；手动压缩 turn 无）</li>
 * <li>0~1 条 {@link AssistantMessage}（id = turnId，普通 turn 的 AI 回复；手动压缩 turn 无）</li>
 * <li>0~N 条 {@link CompactionMessage}（turnId 字段标识归属；自动压缩归当前 turn，手动压缩作为独立 turn）</li>
 * </ul>
 *
 * <p>
 * 游标语义（向上翻页）：nextCursor 为当前页最旧 turn 的 turnId，前端下次查询传 before=nextCursor 即可取更早的历史； null
 * 表示当前页为空，已到最早。
 * </p>
 *
 * @param turns 当前页 turn 列表（按 lastSeq 升序，不可变副本）
 * @param nextCursor 下一页游标（当前页首条 turn 的 turnId），null 表示已到最早
 * @param totalTurns 会话内 turn 总数（不受游标/分页影响，供前端导航栏填充骨架）
 */
public record TurnPage(List<Turn> turns, TurnId nextCursor, long totalTurns) {

	public TurnPage {
		if (turns == null) {
			throw new IllegalArgumentException("turn 列表不能为空");
		}
		turns = List.copyOf(turns);
	}

	/**
	 * 单个 turn 聚合视图。
	 *
	 * @param turnId turn 唯一标识
	 * @param user 触发该 turn 的用户消息，可 null（手动压缩 turn 无用户输入）
	 * @param assistant 该 turn 的 AI 回复消息，可 null（手动压缩 turn 无 AI 回复；turn 进行中尚无）
	 * @param compaction 该 turn 内的压缩消息列表（自动压缩可能有 0~N 条；手动压缩为 1 条），不可空
	 * @param lastSeq 该 turn 最后一条消息的 durable seq，用于排序与游标
	 */
	public record Turn(TurnId turnId, UserMessage user, AssistantMessage assistant, List<CompactionMessage> compaction,
			long lastSeq) {

		public Turn {
			if (turnId == null) {
				throw new IllegalArgumentException("turnId 不能为空");
			}
			compaction = compaction == null ? List.of() : List.copyOf(compaction);
		}

	}

}
