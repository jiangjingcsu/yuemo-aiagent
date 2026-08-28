package com.yuemo.ai.chat.infrastructure.ai.tool.loader;

import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolSpec;

import org.springframework.stereotype.Component;

/**
 * 工具定义组装器（infrastructure 层防腐层，翻译原始数据为领域聚合根）。
 * <p>
 * 职责：调用 {@link ToolFileReader} 读取文件原始字符串，翻译为领域值对象 {@link ToolSpec}，
 * 最终调 {@link Tool#create} 构建聚合根实例。
 * </p>
 *
 * <p>
 * <b>防腐层意义</b>：领域层不感知文件格式（markdown/json）、不感知 classpath 路径。 明天改成从数据库读定义， 换一个 Assembler
 * 实现即可，领域一行不动。
 * </p>
 *
 * <p>
 * <b>不构建配置</b>：运行时配置不进聚合根，由 infrastructure 执行器实时从 {@code ToolConfigPort} 读取。
 * 故本类只组装 spec，不再有 buildConfig 分发。
 * </p>
 *
 * <p>
 * 组装流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["assembleTool(type)"] --> B["assembleDefinition(toolName)"]
 *     B --> C["读 description.md"]
 *     B --> D["读 inputschema.json"]
 *     C --> E["构造 ToolSpec"]
 *     D --> E
 *     E --> F["Tool.create(type, spec)"]
 * ```
 * @formatter:on
 */
@Component
public class ToolAssembler {

	private final ToolFileReader fileReader;

	public ToolAssembler(ToolFileReader fileReader) {
		this.fileReader = fileReader;
	}

	/**
	 * 从 classpath 文件加载并组装工具定义值对象。
	 * <p>
	 * 流程：读 description.md → 读 inputschema.json → 构造 {@link ToolSpec}（紧凑构造器校验不变量）。
	 * </p>
	 * <p>
	 * 注意：{@code toolName} 仅用于定位文件路径（{@code tools/{toolName}/}）， 不放入 ToolSpec——工具名的单一来源是
	 * {@link ToolType#toolName()}（枚举常量），避免重复存储。
	 * </p>
	 * @param toolName 工具名（仅用于定位文件路径）
	 * @return 工具定义值对象（已通过不变量校验）
	 * @throws IllegalStateException 文件缺失（由 {@link ToolFileReader} 抛出）
	 * @throws IllegalArgumentException 内容非法（由 {@link ToolSpec} 紧凑构造器抛出）
	 */
	public ToolSpec assembleDefinition(String toolName) {
		String descriptionText = fileReader.readDescription(toolName);
		String inputSchemaJson = fileReader.readInputSchema(toolName);
		return new ToolSpec(descriptionText, inputSchemaJson);
	}

	/**
	 * 组装工具聚合根（加载 spec + 创建 Tool）。
	 * <p>
	 * 流程：调 {@link #assembleDefinition(String)} 加载规格 → {@link Tool#create} 构建聚合根。 由
	 * {@code FileBasedToolRepository} 启动时遍历 {@link ToolType} 调用。
	 * </p>
	 * @param type 工具类型（提供工具名与危险类别）
	 * @return 工具聚合根实例（已通过不变量校验）
	 */
	public Tool assembleTool(ToolType type) {
		ToolSpec spec = assembleDefinition(type.toolName());
		return Tool.create(type, spec);
	}

}
