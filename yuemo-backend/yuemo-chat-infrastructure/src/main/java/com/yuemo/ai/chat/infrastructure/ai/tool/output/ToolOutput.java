package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.yuemo.ai.chat.domain.model.session.event.ToolStructuredOutput;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;

/**
 * 工具结构化输出契约 -- 所有工具执行器返回的结构化结果都实现本接口。
 * <p>
 * <b>设计动机</b>：替代旧 {@code ToolExecutionContext.setStructuredResult(Object)} 旁路写入方式。
 * 旧方式类型擦除为 {@link Object}，前端只能靠 {@code kind} 字符串字面量判别，编译期无契约保障。 本接口通过 {@code sealed} +
 * {@code permits} 列表收敛所有变体，新增 Output 必须显式声明，否则 sealed 编译失败。
 * </p>
 *
 * <p>
 * <b>kind 判别字段</b>：通过 {@link JsonTypeInfo} 声明 {@code "kind"} 为类型判别字段， 各子类用
 * {@link com.fasterxml.jackson.annotation.JsonTypeName @JsonTypeName} 引用下方常量声明自身类型名。 序列化时
 * Jackson 自动输出 {@code "kind": "xxx"}，前端按此字段判别渲染分支。 <b>子类 record 不包含 kind
 * component</b>，调用方无法传入错误 kind，类型名只能在子类 {@code @JsonTypeName} 注解里以编译期常量声明。
 * </p>
 *
 * <p>
 * <b>归属选择</b>：放在 infrastructure 层而非 domain 层。原因：ToolOutput 是「前端渲染契约」（DTO/VO），
 * 字段可能包含渲染优化后的派生数据（如 WriteOutput.content 是截断后的预览，业务真相是写入文件的完整内容）。 放 domain
 * 会让领域层依赖前端渲染需求，污染领域模型。
 * </p>
 *
 * <p>
 * <b>与域层 ToolStructuredOutput 的关系</b>：本接口继承域层接口 {@link ToolStructuredOutput}（同样标注
 * {@link JsonTypeInfo}），让 {@code ToolResult.structured} 字段 声明为域层接口类型时，Jackson 仍能正确注入
 * {@code kind} 判别字段。域层接口仅承担多态序列化契约，不含业务方法； 本接口在域层契约之上 增加 {@code sealed + permits} 收敛变体与
 * {@link #toModelContent()} 给 LLM 的内容转换。
 * </p>
 *
 * <p>
 * <b>前后端契约同步</b>：本接口是后端结构化输出的单一真相源。 前端
 * {@code yuemo-frontend/src/renderer/src/types/tool-structured.ts} 中的 TypeScript
 * interface 必须与本接口的 permits 列表中的子类严格对齐（字段名、可空性）。
 * </p>
 *
 * <p>
 * <b>给 LLM 的内容（toModelContent）</b>：默认返回空列表，表示 LLM 直接消费 structured 序列化后的 JSON 字符串 （对齐
 * opencode tool-output-store.ts:142-147）。 工具若需要给 LLM 看与 structured JSON 不同的可读文本 （如
 * ReadOutput 只有 filePath，但 LLM 需要看到文件内容），则重写本方法返回 {@link ToolContent} 列表。
 * </p>
 */
public sealed interface ToolOutput extends ToolStructuredOutput
		permits ReadOutput, WriteOutput, EditOutput, GrepOutput, GlobOutput, ShellOutput, WebFetchOutput,
		WebSearchOutput, TodoOutput, WorkflowOutput, InvokeAgentOutput, ReportOutput {

	/** Read 工具判别字段值，子类 {@code @JsonTypeName} 引用，消除硬编码 */
	String READ = "read";

	/** Write 工具判别字段值 */
	String WRITE = "write";

	/** Edit 工具判别字段值 */
	String EDIT = "edit";

	/** Grep 工具判别字段值 */
	String GREP = "grep";

	/** Glob 工具判别字段值 */
	String GLOB = "glob";

	/** Shell 工具判别字段值（Bash/PowerShell 共用） */
	String SHELL = "shell";

	/** InvokeAgent 工具判别字段值 */
	String AGENT = "agent";

	/** WebSearch 工具判别字段值 */
	String WEBSEARCH = "websearch";

	/** WebFetch 工具判别字段值 */
	String WEBFETCH = "webfetch";

	/** TodoWrite 工具判别字段值 */
	String TODO = "todo";

	/** Workflow 工具判别字段值 */
	String WORKFLOW = "workflow";

	/** ReportFindings 工具判别字段值 */
	String REPORT_FINDINGS = "report_findings";

	/**
	 * 转换为给 LLM 的可读内容块。
	 * <p>
	 * 默认返回空列表，由
	 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter}
	 * 把 structured 序列化为 JSON 字符串喂给 LLM。 工具可重写此方法，提供更易读的文本表达。
	 * </p>
	 * @return 给 LLM 的内容块列表，空列表表示走 structured JSON 兜底
	 */
	default List<ToolContent> toModelContent() {
		return List.of();
	}

}
