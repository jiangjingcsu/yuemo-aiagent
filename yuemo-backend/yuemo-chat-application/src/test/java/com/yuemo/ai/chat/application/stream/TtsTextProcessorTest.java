package com.yuemo.ai.chat.application.stream;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * {@link TtsTextProcessor} 单元测试 —— 验证可播报文本提取规则。
 */
class TtsTextProcessorTest {

	private final TtsTextProcessor processor = new TtsTextProcessor();

	@Test
	void 空文本与空白返回空串() {
		assertThat(processor.extractSpeakableText(null)).isEmpty();
		assertThat(processor.extractSpeakableText("")).isEmpty();
		assertThat(processor.extractSpeakableText("   \n\t ")).isEmpty();
	}

	@Test
	void 纯代码块返回空串() {
		String code = "```java\nSystem.out.println(\"hello\");\n```";
		assertThat(processor.extractSpeakableText(code)).isEmpty();
	}

	@Test
	void 纯URL返回空串() {
		assertThat(processor.extractSpeakableText("https://www.example.com/foo/bar")).isEmpty();
	}

	@Test
	void 纯LaTeX公式返回空串() {
		assertThat(processor.extractSpeakableText("$E=mc^2$")).isEmpty();
		assertThat(processor.extractSpeakableText("$$x_1 + x_2 = 10$$")).isEmpty();
	}

	@Test
	void 纯emoji返回空串() {
		assertThat(processor.extractSpeakableText("😀🎉")).isEmpty();
	}

	@Test
	void Markdown标记返回空串() {
		assertThat(processor.extractSpeakableText("##  ")).isEmpty();
		assertThat(processor.extractSpeakableText("---")).isEmpty();
	}

	@Test
	void 表格行内容被保留() {
		// 表格分隔符（|）被剥离，但单元格内的字母内容仍可播报
		assertThat(processor.extractSpeakableText("| a | b |")).isEqualTo("a b");
	}

	@Test
	void 普通文本原样保留() {
		assertThat(processor.extractSpeakableText("你好，世界")).isEqualTo("你好，世界");
	}

	@Test
	void 混合文本仅保留可播报部分() {
		// 行内代码保留内部文本、URL 剥离
		String input = "你好，这是**重点**内容 https://example.com 以及 `inline 代码`。";
		assertThat(processor.extractSpeakableText(input)).isEqualTo("你好，这是重点内容 以及 inline 代码。");
	}

	@Test
	void 行内代码保留内部文本() {
		// 对齐开源项目：`01-`、`02-` 应读作 "01-"、"02-" 而非被整体丢弃
		assertThat(processor.extractSpeakableText("大多是以 `01-`、`02-` 编号的 Markdown 笔记。"))
			.isEqualTo("大多是以 01-、02- 编号的 Markdown 笔记。");
	}

	@Test
	void 链接保留文本丢弃URL() {
		assertThat(processor.extractSpeakableText("详见 [官方文档](https://example.com/doc) 页面")).isEqualTo("详见 官方文档 页面");
	}

	@Test
	void 图片整段丢弃() {
		assertThat(processor.extractSpeakableText("看这张 ![示意图](https://example.com/a.png) 图")).isEqualTo("看这张 图");
	}

	@Test
	void 折叠连续空白() {
		assertThat(processor.extractSpeakableText("第一句   第二句\n\n第三句")).isEqualTo("第一句 第二句 第三句");
	}

	@Test
	void 不误伤货币符号或下划线() {
		// 行内 LaTeX 规则要求内部无空白，避免把 "价格 $5 元" 误当作公式
		assertThat(processor.extractSpeakableText("价格 $5 元")).isEqualTo("价格 $5 元");
		// 单字符下划线（snake_case）与星号（乘法）不应被剥离
		assertThat(processor.extractSpeakableText("a_b 与 2*3")).isEqualTo("a_b 与 2*3");
	}

	// ===== TN 文本规范化 =====

	@Test
	void 百分号前置读法() {
		// 用户实际踩坑场景：84.5% 曾被读错/拆段
		assertThat(processor.extractSpeakableText("准确率达到了 84.5%，再创新高。")).isEqualTo("准确率达到了 百分之84.5，再创新高。");
		assertThat(processor.extractSpeakableText("覆盖率为 95% 左右")).isEqualTo("覆盖率为 百分之95 左右");
	}

	@Test
	void 千分位合并() {
		assertThat(processor.extractSpeakableText("总收入 1,000,000 元")).isEqualTo("总收入 1000000 元");
		// 非标准三位分组不合并
		assertThat(processor.extractSpeakableText("编号 1,23 和 4,56")).isEqualTo("编号 1,23 和 4,56");
	}

	@Test
	void 货币符号转读() {
		assertThat(processor.extractSpeakableText("价格 $5")).isEqualTo("价格 5美元");
		assertThat(processor.extractSpeakableText("花费 $1,000")).isEqualTo("花费 1000美元");
		assertThat(processor.extractSpeakableText("共 ￥88")).isEqualTo("共 88元");
	}

	@Test
	void 温度与度数符号转读() {
		assertThat(processor.extractSpeakableText("今天 26℃ 很热")).isEqualTo("今天 26摄氏度 很热");
		assertThat(processor.extractSpeakableText("温度 30°C")).isEqualTo("温度 30摄氏度");
		assertThat(processor.extractSpeakableText("温度 86℉")).isEqualTo("温度 86华氏度");
		assertThat(processor.extractSpeakableText("角度 45°")).isEqualTo("角度 45度");
	}

	@Test
	void 箭头转读且不误伤比较符() {
		assertThat(processor.extractSpeakableText("状态 A → B")).isEqualTo("状态 A 变为 B");
		assertThat(processor.extractSpeakableText("x -> y")).isEqualTo("x 变为 y");
		assertThat(processor.extractSpeakableText("配置 => 生效")).isEqualTo("配置 变为 生效");
		assertThat(processor.extractSpeakableText("a > b")).isEqualTo("a 大于 b");
		assertThat(processor.extractSpeakableText("a < b")).isEqualTo("a 小于 b");
	}

	@Test
	void 数学与逻辑符号转读() {
		assertThat(processor.extractSpeakableText("A ≥ B")).isEqualTo("A 大于等于 B");
		assertThat(processor.extractSpeakableText("A ≤ B")).isEqualTo("A 小于等于 B");
		assertThat(processor.extractSpeakableText("约 ≈ 10")).isEqualTo("约 约等于 10");
		assertThat(processor.extractSpeakableText("3 × 4")).isEqualTo("3 乘 4");
		assertThat(processor.extractSpeakableText("8 ÷ 2")).isEqualTo("8 除 2");
		assertThat(processor.extractSpeakableText("R&D 部门")).isEqualTo("R和D 部门");
	}

	@Test
	void 数字范围波浪转读() {
		assertThat(processor.extractSpeakableText("耗时 5~10 分钟")).isEqualTo("耗时 5到10 分钟");
		assertThat(processor.extractSpeakableText("区间 3～5 天")).isEqualTo("区间 3到5 天");
		// 非数字间的波浪号不转（如路径前缀）
		assertThat(processor.extractSpeakableText("位于 ~ 目录下")).isEqualTo("位于 ~ 目录下");
	}

}