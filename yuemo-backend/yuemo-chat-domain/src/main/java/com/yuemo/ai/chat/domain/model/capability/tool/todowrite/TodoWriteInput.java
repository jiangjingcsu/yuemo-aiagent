package com.yuemo.ai.chat.domain.model.capability.tool.todowrite;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;
import com.yuemo.ai.chat.domain.model.configuration.TodoItem;

/**
 * TodoWrite 工具输入参数（对齐 Claude Code / opencode TodoWrite 协议）。
 *
 * <p>
 * LLM 通过本参数维护结构化任务清单，<b>覆盖式更新</b>语义：每次调用传入完整任务列表替换旧列表，不是增量修改。 LLM
 * 应在每次调用时重新审视所有任务的状态，确保清单反映真实进度。
 * </p>
 *
 * @param todos 完整的任务列表（覆盖式替换旧列表）
 */
public record TodoWriteInput(List<TodoItem> todos) implements ToolInput {

}
