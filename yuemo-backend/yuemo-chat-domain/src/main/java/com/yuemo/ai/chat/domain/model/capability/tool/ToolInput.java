package com.yuemo.ai.chat.domain.model.capability.tool;

/**
 * 工具输入标记接口。
 * <p>
 * 所有工具的输入参数 record 实现本接口，使 {@link ToolPolicy} 的泛型约束
 * {@code ToolPolicy<T extends ToolInput, D>} 能在编译期保证输入类型安全，杜绝运行期类型擦除导致的
 * ClassCastException。
 * </p>
 * <p>
 * 空标记接口：仅承担类型约束职责，不声明任何方法。各工具的输入 record 自行定义字段（如 FileReadInput 的
 * file_path/offset/limit/pages）。
 * </p>
 */
public interface ToolInput {

}
