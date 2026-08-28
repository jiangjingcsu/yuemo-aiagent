package com.yuemo.ai.chat.domain.model.capability.tool.webfetch;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;

/**
 * {@link WebFetchToolPolicy} 决策策略单元测试。
 * <p>
 * 覆盖 filter 取值校验（none/pruning/bm25/非法值）与 query 透传；filter 缺省为 none 不改变现有行为。
 * </p>
 */
@DisplayName("WebFetch 决策策略")
class WebFetchToolPolicyTest {

	private final WebFetchToolPolicy policy = new WebFetchToolPolicy();

	/** 构造指定参数的决定请求；tool 与本校验无关，传 null。 */
	private Decision decide(String url, String format, Integer timeout, String filter, String query) {
		ToolCallRequest<WebFetchInput> req = new ToolCallRequest<>(
				new WebFetchInput(url, format, timeout, filter, query), "", "call_test_1", null, null, 0);
		return policy.decide(null, req);
	}

	@Test
	void filter缺省为none() {
		Decision decision = decide("https://example.com", "markdown", null, null, null);

		assertThat(decision).isInstanceOf(WebFetchDecision.FetchUrl.class);
		WebFetchDecision.FetchUrl f = (WebFetchDecision.FetchUrl) decision;
		assertThat(f.filter()).isEqualTo("none");
		assertThat(f.format()).isEqualTo("markdown");
	}

	@Test
	void filterPruning与query正常透传() {
		Decision decision = decide("https://example.com", "markdown", null, "pruning", null);

		assertThat(decision).isInstanceOf(WebFetchDecision.FetchUrl.class);
		WebFetchDecision.FetchUrl f = (WebFetchDecision.FetchUrl) decision;
		assertThat(f.filter()).isEqualTo("pruning");
		assertThat(f.query()).isNull();
	}

	@Test
	void filterBm25携带query透传() {
		Decision decision = decide("https://example.com", "markdown", null, "bm25", "线程安全");

		assertThat(decision).isInstanceOf(WebFetchDecision.FetchUrl.class);
		WebFetchDecision.FetchUrl f = (WebFetchDecision.FetchUrl) decision;
		assertThat(f.filter()).isEqualTo("bm25");
		assertThat(f.query()).isEqualTo("线程安全");
	}

	@Test
	void filter大小写归一化() {
		Decision decision = decide("https://example.com", "markdown", null, "PRUNING", null);

		assertThat(decision).isInstanceOf(WebFetchDecision.FetchUrl.class);
		assertThat(((WebFetchDecision.FetchUrl) decision).filter()).isEqualTo("pruning");
	}

	@Test
	void filter非法值返回拒绝() {
		Decision decision = decide("https://example.com", "markdown", null, "regex", null);

		assertThat(decision).isInstanceOf(Reject.class);
		assertThat(((Reject) decision).reason()).contains("filter");
	}

	@Test
	void formatHtml仍可携带filter但不影响参数校验() {
		Decision decision = decide("https://example.com", "html", null, "pruning", null);

		assertThat(decision).isInstanceOf(WebFetchDecision.FetchUrl.class);
		WebFetchDecision.FetchUrl f = (WebFetchDecision.FetchUrl) decision;
		assertThat(f.format()).isEqualTo("html");
		assertThat(f.filter()).isEqualTo("pruning");
	}

}
