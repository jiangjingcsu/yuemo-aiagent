package com.yuemo.ai.chat.application.service;

import com.yuemo.ai.chat.application.query.SessionProjector;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.chatcontext.RequestRuntime;
import com.yuemo.ai.chat.domain.model.chatcontext.TurnToolWhitelistHolder;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.usage.SessionUsage;

/**
 * turn 级容器（按 turn 生命周期管理）。
 * <p>
 * 承载「session + 全部运行时状态」。每个 turn 开始时由 {@link SessionRuntimeRegistry#beginTurnCache} 创建（从
 * SessionMeta.json + .events.jsonl 加载填充）， turn 结束时由
 * {@link SessionRuntimeRegistry#endTurnCache} 清理（置 null 等 GC 回收）。 turn 进行中前端只读不改本容器；turn
 * 结束后容器消亡，前端读取历史走按需临时重建。
 * </p>
 * <p>
 * 历史消息全程以事件流（.events.jsonl）为唯一真相源，本容器仅为加速 turn 内访问。
 * </p>
 *
 * <p>
 * <b>工具白名单归属</b>：静态工具白名单 {@code ToolWhitelist} 已迁入 {@link ChatContext}（经其
 * {@link ToolStore} 持有，属上下文工具集策略），本容器不再单持。仅保留执行期动态白名单
 * {@link TurnToolWhitelistHolder}（工具执行权限检查用）。
 * </p>
 *
 * @param session Session 聚合根（turn 开始从 SessionMeta.json 加载）
 * @param chatContext LLM 上下文（MessageStore + SystemPromptStore + ToolStore +
 * CompactionEngine，从 jsonl 回放）
 * @param projector 前端视图投影器（从 jsonl 回放）
 * @param sessionUsage 累积账本（turn 开始从 meta 恢复基线，turn 结束写回 meta）
 * @param runtime 运行时元数据（workspace/model/agent/subagentDepth）
 * @param turnToolWhitelistHolder turn 级工具白名单容器
 * @param memoryActive 本 turn 记忆系统激活标记（per-turn 内存级）：记忆开关开启且探索（embedding 可达性探测）成功时为
 * true，据此决定是否注入记忆工具到白名单、是否执行记忆召回/提取/反思等记忆组件
 */
public record TurnScopedCache(Session session, ChatContext chatContext, SessionProjector projector,
		SessionUsage sessionUsage, RequestRuntime runtime, TurnToolWhitelistHolder turnToolWhitelistHolder,
		boolean memoryActive) {
}
