package com.yuemo.ai.chat.domain.port.gateway;

/**
 * 额外日志记录端口（被驱动端口）。
 * <p>
 * 与主日志系统隔离的异步审计日志：记录用户关心的调试/审计信息（如 LLM 结构化输出解析失败时的原始文本）。 由 infrastructure
 * 层实现（{@code ExtraLogExecutor}），供 application 层调用。
 * </p>
 * <p>
 * 契约：实现方负责<b>异步落盘且绝不阻塞调用线程</b>（内部队列满时丢弃并告警，由实现方决定）， 并按日期分文件写入
 * {@code ~/.yuemoagent/logs/}（与 llm-http 日志并列）。
 * </p>
 */
public interface ExtraLogPort {

	/**
	 * 异步记录一条额外日志（不阻塞调用线程）。
	 * @param sourceClass 来源类（记录「哪个类」出现的记录/报错）
	 * @param method 来源方法名（记录「哪个方法」出现的记录/报错）
	 * @param content 记录内容（如报错信息 + 现场原始数据）
	 */
	void record(Class<?> sourceClass, String method, String content);

}
