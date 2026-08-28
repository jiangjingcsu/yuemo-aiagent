package com.yuemo.ai.chat.domain.model.session.event;

import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * 工具结构化输出的域级契约（前端渲染契约的域抽象）。
 *
 * <p>
 * <b>设计动机</b>：{@link ToolResult#structured} 字段原声明为 {@link Object}，导致 Jackson 3.x 在序列化时
 * 不会应用子类型上的 {@link JsonTypeInfo} 注解，{@code kind} 判别字段丢失，前端无法识别工具类型。 本接口作为
 * {@code structured} 字段的声明类型，让 Jackson 通过接口上的 {@link JsonTypeInfo} 注解正确注入 {@code kind}
 * 字段。
 * </p>
 *
 * <p>
 * <b>归属选择</b>：放在 domain 层而非 infrastructure 层。原因：
 * </p>
 * <ul>
 * <li>{@link ToolResult} 在 domain 层，字段类型必须可见于 domain 层</li>
 * <li>本接口仅声明多态序列化契约（无业务方法），不引入 infrastructure 层渲染逻辑</li>
 * <li>infrastructure 层的 {@code ToolOutput} 接口 extends 本接口，保留原渲染契约归属不变</li>
 * </ul>
 *
 * <p>
 * <b>kind 判别字段</b>：通过 {@link JsonTypeInfo} 声明 {@code "kind"} 为类型判别字段， 各子类用
 * {@link com.fasterxml.jackson.annotation.JsonTypeName @JsonTypeName} 引用
 * {@code ToolOutput} 接口常量声明自身类型名。 序列化时 Jackson 自动输出 {@code "kind": "xxx"}，前端按此字段判别渲染分支。
 * <b>子类 record 不包含 kind component</b>，调用方无法传入错误 kind，类型名只能在子类 {@code @JsonTypeName}
 * 注解里以编译期常量声明。
 * </p>
 *
 * <p>
 * <b>前后端契约同步</b>：本接口是后端结构化输出的单一真相源。 前端
 * {@code yuemo-frontend/src/renderer/src/types/tool-structured.ts} 中的 TypeScript
 * interface 必须与 infrastructure 层 {@code ToolOutput} 的 permits 列表中的子类严格对齐（字段名、可空性）。
 * </p>
 *
 * @author yuemo
 * @see ToolResult#structured()
 * @see com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutput infrastructure 层具体实现
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind", visible = true)
public interface ToolStructuredOutput {

}
