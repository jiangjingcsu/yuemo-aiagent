package com.yuemo.ai.chat.infrastructure.tts.triggerpolicy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.session.TtsSegment;

/**
 * {@link SentenceBoundaryTtsTriggerPolicy} 单元测试 —— 验证智能句边界判定规则
 * （小数点/缩写/省略号/引号/编号保护、不定态挂起、短句合并、首段加速）。
 */
class SentenceBoundaryTtsTriggerPolicyTest {

	private final SentenceBoundaryTtsTriggerPolicy policy = new SentenceBoundaryTtsTriggerPolicy();

	private Optional<TtsSegment> trigger(String buffer) {
		return policy.shouldTrigger(buffer, 0);
	}

	@Test
	void 小数点不是句边界_84点5不拆段() {
		// 用户实际踩坑场景：84.5% 曾被拆成 "84" 与 "5%" 两段播放
		String buffer = "准确率提升了 84.5%，效果显著。";
		Optional<TtsSegment> seg = trigger(buffer);
		assertThat(seg).isPresent();
		// 首段 minLen=6：句号处整句切出，84.5 完整保留
		assertThat(seg.get().text()).isEqualTo("准确率提升了 84.5%，效果显著。");
	}

	@Test
	void 小数点不定态挂起_等待下一字符消歧() {
		// buffer 以 "84." 结尾：无法判定小数点还是句号，应挂起返回 empty
		assertThat(trigger("准确率提升了 84.")).isEmpty();
		// 下一字符到达，判定为小数点：继续等待句边界
		assertThat(trigger("准确率提升了 84.5")).isEmpty();
		// 数字后句点 + 空白：判定为英文句号边界（数字结尾句子）
		Optional<TtsSegment> seg = trigger("The result is 84. Next one.");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("The result is 84.");
	}

	@Test
	void 版本号内部的点不切分() {
		// v2.3.1：2.3 与 3.1 都是小数点形态，跳过；句号处切出
		Optional<TtsSegment> seg = trigger("升级到了 v2.3.1 版本。");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("升级到了 v2.3.1 版本。");
	}

	@Test
	void 常见缩写后的点不切分() {
		// e.g. 是缩写，其点不是句边界
		Optional<TtsSegment> seg = trigger("例如 e.g. 苹果和香蕉这类水果都很常见。");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("例如 e.g. 苹果和香蕉这类水果都很常见。");
		// vs. 同理
		assertThat(trigger("对比 A vs. B 的差异。")).isPresent();
	}

	@Test
	void 长单词尾部不误判为缩写() {
		// "apple." 尾部虽撞上字母，但点前词 "apple" 不在缩写表，按句号切
		Optional<TtsSegment> seg = trigger("I have an apple. Do you like it?");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("I have an apple.");
	}

	@Test
	void 省略号整体作为边界() {
		// 连续点（ASCII 省略号）不逐点切分
		Optional<TtsSegment> seg = trigger("让我想想......");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("让我想想......");
		// Unicode 省略号 … 是边界字符
		assertThat(trigger("等等…好吧。")).isPresent();
	}

	@Test
	void 句末闭合引号吸附进段尾() {
		// 句号在引号内：边界后移到闭合引号之后，下一段不以引号开头
		Optional<TtsSegment> seg = trigger("他说\"明天出发。\"然后离开了。");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("他说\"明天出发。\"");
	}

	@Test
	void 列表编号的点不是句边界() {
		// "1. " 行首编号不切（曾把 "1." 切成独立段播成"一"）
		Optional<TtsSegment> seg = trigger("1. 安装依赖。");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("1. 安装依赖。");
	}

	@Test
	void 短句合并_不单独成段() {
		// 首段 minLen=6：前两个短句累计到 6 字才切出
		Optional<TtsSegment> seg = trigger("好的。明白了。这就去办。");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("好的。明白了。");
	}

	@Test
	void 常规段最小长度为10() {
		// 非首段（consumedOffset>0）minLen=10：分号处 6 字不足，合并到句号处 12 字切出
		String buffer = "0123456789这是分号前；这是分号后。";
		Optional<TtsSegment> seg = policy.shouldTrigger(buffer, 10);
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("这是分号前；这是分号后。");
		assertThat(seg.get().newConsumedOffset()).isEqualTo(buffer.length());
	}

	@Test
	void 分号与换行是句边界() {
		// 分号边界（长度达标时）
		String buffer = "第一步先完成安装依赖；第二步再配置运行环境。";
		Optional<TtsSegment> seg = trigger(buffer);
		assertThat(seg).isPresent();
		// 首段 minLen=6：分号处已 11 字，直接在分号切
		assertThat(seg.get().text()).isEqualTo("第一步先完成安装依赖；");
	}

	@Test
	void 连续叹号与重复句号整体吸附() {
		Optional<TtsSegment> seg = trigger("太好了！！！今天真是幸运日。");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("太好了！！！");
	}

	@Test
	void 无边界时返回空等待累积() {
		assertThat(trigger("这是一段没有任何句末标点的文本")).isEmpty();
	}

	@Test
	void 尾部强制触发兜底收口() {
		// 不定态挂起残留（如 "3.14" 结尾）由 forceTrigger 兜底
		String buffer = "最终结果是 3.14";
		assertThat(trigger(buffer)).isEmpty();
		Optional<TtsSegment> seg = policy.forceTrigger(buffer, 0);
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("最终结果是 3.14");
	}

	@Test
	void 英文正常句号仍切分() {
		Optional<TtsSegment> seg = trigger("This is a test. Next sentence.");
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("This is a test.");
	}

	@Test
	void consumedOffset越界返回空() {
		assertThat(policy.shouldTrigger("abc", 5)).isEmpty();
		assertThat(policy.shouldTrigger("abc", -1)).isEmpty();
		assertThat(policy.shouldTrigger("", 0)).isEmpty();
	}

}
