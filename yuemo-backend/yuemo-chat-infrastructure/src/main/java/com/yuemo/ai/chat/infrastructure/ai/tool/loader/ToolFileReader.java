package com.yuemo.ai.chat.infrastructure.ai.tool.loader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 工具定义文件读取器（infrastructure 层，纯技术 IO，无业务逻辑）。
 * <p>
 * 职责：从 classpath 读取工具定义文件原始内容，返回字符串。 不做任何解析、映射、领域对象构建——这些由 {@link ToolAssembler}（防腐层）负责。
 * </p>
 *
 * <p>
 * <b>路径约定</b>：工具定义文件固定位于 {@code tools/{toolName}/} 目录下：
 * </p>
 * <ul>
 * <li>描述文件：{@code tools/{toolName}/description.md}</li>
 * <li>Schema 文件：{@code tools/{toolName}/inputschema.json}</li>
 * </ul>
 *
 * <p>
 * <b>快速失败</b>：文件不存在或读取失败抛 {@link IllegalStateException}， 启动期立即暴露配置缺失问题（fail-fast）。
 * </p>
 */
@Component
public class ToolFileReader {

	/** classpath 工具定义文件根目录 */
	private static final String TOOLS_RESOURCE_DIR = "tools/";

	/** 描述文件名 */
	private static final String DESCRIPTION_FILE_NAME = "/description.md";

	/** Schema 文件名 */
	private static final String INPUT_SCHEMA_FILE_NAME = "/inputschema.json";

	/**
	 * 读取工具描述文件（markdown）原始内容。
	 * @param toolName 工具名
	 * @return 描述文件文本内容
	 * @throws IllegalStateException 文件不存在或读取失败
	 */
	public String readDescription(String toolName) {
		return readResource(TOOLS_RESOURCE_DIR + toolName + DESCRIPTION_FILE_NAME);
	}

	/**
	 * 读取工具输入 Schema 文件（JSON）原始内容。
	 * @param toolName 工具名
	 * @return Schema 文件文本内容
	 * @throws IllegalStateException 文件不存在或读取失败
	 */
	public String readInputSchema(String toolName) {
		return readResource(TOOLS_RESOURCE_DIR + toolName + INPUT_SCHEMA_FILE_NAME);
	}

	/**
	 * 读取 classpath 资源文件内容（快速失败策略）。
	 * @param location classpath 路径
	 * @return 文件文本内容
	 * @throws IllegalStateException 文件不存在或读取失败
	 */
	private String readResource(String location) {
		try {
			ClassPathResource resource = new ClassPathResource(location);
			return resource.getContentAsString(StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new IllegalStateException("加载工具配置文件失败: " + location, e);
		}
	}

}
