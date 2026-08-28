package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link WorkflowScriptParser} 解析器单元测试。
 * <p>
 * 覆盖 meta 定位/提取/剥离、括号匹配的字符串容错，以及 import / export 常用错误分类。 meta 字面量求值不在本层（由 infra GraalJS
 * 完成），故不测 meta 内容校验。
 * </p>
 */
@DisplayName("工作流脚本解析器")
class WorkflowScriptParserTest {

	@Test
	void 提取meta字面量与函数体() {
		String source = """
				export const meta = {
				  name: "review",
				  description: "代码审查",
				};
				phase("scan")
				""";

		WorkflowScript script = WorkflowScriptParser.parse(source);

		// 字面量 = 花括号之间的原始内容（含换行与缩进）
		assertThat(script.metaLiteral()).isEqualTo("""
				{
				  name: "review",
				  description: "代码审查",
				}""");
		// 函数体已剥离 meta 语句与尾随分号：meta 前为空 + 空行 + 函数体
		assertThat(script.body()).isEqualTo("\nphase(\"scan\")\n");
	}

	@Test
	void 无meta块时返回整段源码() {
		String source = "phase('a')";

		WorkflowScript script = WorkflowScriptParser.parse(source);

		assertThat(script.metaLiteral()).isNull();
		assertThat(script.body()).isEqualTo(source);
	}

	@Test
	void 保留meta声明之前的注释() {
		String source = """
				// 顶部注释
				export const meta = { name: "x", description: "y" };
				phase("a")
				""";

		WorkflowScript script = WorkflowScriptParser.parse(source);

		assertThat(script.body()).startsWith("// 顶部注释\n");
		assertThat(script.body()).contains("phase(\"a\")");
	}

	@Test
	void 字符串内的大括号不影响括号匹配() {
		String source = """
				export const meta = { name: "a{b}", description: "x} y" };
				phase("a")
				""";

		WorkflowScript script = WorkflowScriptParser.parse(source);

		assertThat(script.metaLiteral()).isEqualTo("{ name: \"a{b}\", description: \"x} y\" }");
		assertThat(script.body()).contains("phase(\"a\")");
	}

	@Test
	void meta声明后非对象字面量抛异常() {
		String source = "export const meta = \"not an object\"\nphase(\"a\")";

		assertThatThrownBy(() -> WorkflowScriptParser.parse(source)).isInstanceOf(WorkflowScriptParseException.class)
			.hasMessageContaining("meta 必须是对象字面量");
	}

	@Test
	void meta括号未闭合抛异常() {
		String source = "export const meta = { name: \"x\"\nphase(\"a\")";

		assertThatThrownBy(() -> WorkflowScriptParser.parse(source)).isInstanceOf(WorkflowScriptParseException.class)
			.hasMessageContaining("大括号未闭合");
	}

	@Test
	void 行首import语句抛错误() {
		String source = "import fs from 'node:fs'\nphase(\"a\")";

		assertThatThrownBy(() -> WorkflowScriptParser.parse(source)).isInstanceOf(WorkflowScriptParseException.class)
			.hasMessageContaining("不支持 import");
	}

	@Test
	void 动态import调用抛错误() {
		String source = """
				export const meta = { name: "x", description: "y" };
				const m = await import('./other.js')
				""";

		assertThatThrownBy(() -> WorkflowScriptParser.parse(source)).isInstanceOf(WorkflowScriptParseException.class)
			.hasMessageContaining("禁止动态 import");
	}

	@Test
	void 多余的export语句抛错误() {
		String source = """
				export const meta = { name: "x", description: "y" };
				export default 1
				""";

		assertThatThrownBy(() -> WorkflowScriptParser.parse(source)).isInstanceOf(WorkflowScriptParseException.class)
			.hasMessageContaining("只允许一个 export const meta");
	}

	@Test
	void 字符串字面量里的import单词不误判() {
		// import 出现在字符串中且非行首、非 import( 形式，不应触发任何错误
		String source = """
				export const meta = { name: "x", description: "y" };
				const prompt = "please import this module"
				phase("a")
				""";

		WorkflowScript script = WorkflowScriptParser.parse(source);

		assertThat(script.body()).contains("please import this module");
	}

	@Test
	void 解析结果可重复() {
		String source = """
				export const meta = { name: "x", description: "y" };
				phase("a")
				""";

		WorkflowScript first = WorkflowScriptParser.parse(source);
		WorkflowScript second = WorkflowScriptParser.parse(source);

		assertThat(first).isEqualTo(second);
	}

}