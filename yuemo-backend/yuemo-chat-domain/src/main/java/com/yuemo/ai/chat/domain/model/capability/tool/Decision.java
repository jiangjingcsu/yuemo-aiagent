package com.yuemo.ai.chat.domain.model.capability.tool;

/**
 * 工具决策结果。
 * <p>
 * 由 {@link ToolPolicy#decide(Tool, ToolCallRequest)} 返回，表达领域层对一次工具调用的决策。决策有两种情况：
 * </p>
 * <ul>
 * <li>{@link Reject}：拒绝执行（参数非法、路径越权、前置条件不满足等），携带拒绝原因</li>
 * <li>工具特定的决策子类型：允许执行，携带执行器所需的结构化参数（如 FileReadDecision.ReadText 携带
 * path/offset/limit）</li>
 * </ul>
 *
 * <p>
 * <b>非 sealed 接口的设计取舍</b>：允许各工具按需定义自己的决策子类型（通常为 sealed interface）， 在对应的
 * {@code ToolExecutor} 中通过 {@code switch} 获得编译期穷尽检查。 若将本接口声明为 sealed 并 {@code permits}
 * 所有工具的决策子类型，则每新增工具都需修改核心接口的 permits 列表， 违反开闭原则且让核心抽象依赖具体工具——故选择非 sealed。
 * </p>
 *
 * <p>
 * <b>决策-执行分离</b>：Decision 仅承载「做什么」的结构化参数，不包含任何 IO 操作。 真正的 IO 由 infrastructure 层的
 * {@code ToolExecutor} 根据 Decision 类型分发执行。 这使领域层可脱离文件系统/网络独立单元测试。
 * </p>
 */
public interface Decision {

}
