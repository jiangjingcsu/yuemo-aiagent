package com.yuemo.ai.chat.infrastructure.log;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * 额外日志记录执行器 —— 与主日志系统隔离的统一异步审计日志。
 * <p>
 * 记录用户关心的调试/审计信息（如 LLM 结构化输出解析失败时的原始文本），按「日志目标」分目录/分文件写入 {@code ~/.yuemoagent/logs/}：默认
 * {@code extra-log/extra-<yyyyMMdd>.log}（{@link WorkspaceLayout.LogTarget#EXTRA}）， 亦可写
 * LLM HTTP 流量日志
 * {@code llm-http/llm-http-<yyyyMMdd>.log}（{@link WorkspaceLayout.LogTarget#LLM_HTTP}）。
 * </p>
 * <p>
 * <b>异步不阻塞</b>：{@link #record} 仅做非阻塞入队（{@code offer}）后立即返回；真正的文件 IO 由专用 daemon 写线程
 * 串行执行，任何情况下都不会阻塞调用线程。队列满时丢弃并节流告警（防止高频丢记录刷屏）。
 * </p>
 * <p>
 * <b>按日分文件</b>：写线程每次写入按当天日期计算文件路径（{@code <prefix>-<日期>.log}），日期变化自然切新文件，
 * 无需手动重建；每条记录独立开文件追加后关闭，无跨天/跨会话共享状态。
 * </p>
 * <p>
 * <b>并发安全</b>：单写线程串行化全部写入，天然避免多线程交错损坏。
 * </p>
 * <p>
 * ponytail: 有界队列 + 单写线程是最简实现（O(1) 入队、无锁竞争）。若未来需要保序多写或更高吞吐，可升级为 批量写 + 定时
 * flush；若需要不丢任何记录，可把「队列满即丢」改为阻塞式 {@code put}（会牺牲不阻塞调用方）。
 * </p>
 */
@Slf4j
@Component
public class ExtraLogExecutor implements ExtraLogPort, DisposableBean {

	/** 有界队列容量：满时丢弃并告警，绝不阻塞调用线程 */
	private static final int QUEUE_CAPACITY = 10_000;

	/** 队列满丢记录的告警节流阈值：每丢 N 条告警一次，避免刷屏 */
	private static final int DROP_WARN_EVERY = 100;

	/** 写线程空闲轮询超时（毫秒）：超时后重新检查退出标志 */
	private static final long POLL_TIMEOUT_MS = 500;

	/** 记录段分隔符（可读性优先，固定长度） */
	private static final String HEADER = "════════";

	/** 记录时间戳格式 */
	private static final DateTimeFormatter TS_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

	/** 待写入记录队列（有界，写线程串行消费） */
	private final BlockingQueue<Record> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);

	/** 运行标志：false 时写线程退出并排空剩余记录 */
	private final AtomicBoolean running = new AtomicBoolean(true);

	/** 专用写线程引用（destroy 时打断以尽快退出） */
	private volatile Thread writerThread;

	/** 累计丢弃记录数（仅用于节流告警） */
	private long droppedCount;

	public ExtraLogExecutor() {
		Thread thread = Thread.ofPlatform().daemon(true).name("extra-log-writer").start(this::drainLoop);
		this.writerThread = thread;
	}

	@Override
	public void record(Class<?> sourceClass, String method, String content) {
		// 默认写入通用额外日志目标（extra-<日期>.log）
		record(WorkspaceLayout.LogTarget.EXTRA, sourceClass, method, content);
	}

	/**
	 * 记录到指定日志目标（如 LLM HTTP 流量日志 {@code LogTarget.LLM_HTTP}）。
	 * <p>
	 * 异步非阻塞：仅入队后立即返回，实际落盘由专用写线程串行完成。
	 * </p>
	 */
	public void record(WorkspaceLayout.LogTarget target, Class<?> sourceClass, String method, String content) {
		String source = sourceClass != null ? sourceClass.getSimpleName() : "?";
		Record rec = new Record(target, LocalDateTime.now(), source, method, content);
		if (!queue.offer(rec)) {
			// 队列满：丢弃（保证不阻塞调用线程），节流告警
			droppedCount++;
			if (droppedCount % DROP_WARN_EVERY == 1) {
				log.warn("额外日志队列已满，丢弃记录: {}#{} | 前 {} 字符: {}", source, method, DROP_WARN_EVERY,
						abbreviate(content, DROP_WARN_EVERY));
			}
		}
	}

	/**
	 * 写线程主体：空闲轮询队列，取到记录即按当天日期落盘；停止后一次性排空剩余记录。
	 * <p>
	 * 错误隔离在单条记录粒度（{@link #write} 内部兜底），任意一条记录写失败都不会杀死写线程或中断排空。
	 * </p>
	 */
	private void drainLoop() {
		while (running.get()) {
			try {
				Record rec = queue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
				if (rec != null) {
					write(rec);
				}
			}
			catch (InterruptedException e) {
				// destroy() 打断以加速退出；文件 IO 不受中断位影响，后续排空可正常完成
				Thread.currentThread().interrupt();
				break;
			}
		}
		// 停止后排空剩余记录（drainTo 原子取出当前全部积压），避免 shutdown 时丢尾部日志
		List<Record> rest = new ArrayList<>(QUEUE_CAPACITY);
		queue.drainTo(rest);
		for (Record rec : rest) {
			write(rec);
		}
	}

	/**
	 * 将一条记录追加到当天日志文件（每条独立开文件追加后关闭，无跨天状态）。
	 * <p>
	 * 捕获 {@link Exception} 兜底：单条记录失败仅告警并跳过，不影响写线程继续处理后续记录（也不会让排空半途中断）。
	 * </p>
	 */
	private void write(Record rec) {
		try {
			Path file = WorkspaceLayout.logFile(rec.target(), LocalDate.now());
			Files.createDirectories(file.getParent());
			try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
				writer.write(HEADER + " " + TS_FORMAT.format(rec.timestamp()) + " " + rec.source() + "#" + rec.method()
						+ " " + HEADER);
				writer.newLine();
				if (rec.content() != null && !rec.content().isEmpty()) {
					writer.write(rec.content());
					writer.newLine();
				}
				// 段尾空行分隔，便于按段阅读/切分
				writer.newLine();
			}
		}
		catch (Exception e) {
			log.warn("额外日志写入失败: error={}", e.getMessage());
		}
	}

	@Override
	public void destroy() {
		running.set(false);
		Thread thread = writerThread;
		if (thread != null && thread != Thread.currentThread()) {
			thread.interrupt(); // 打断轮询，让写线程尽快退出并排空
			try {
				// 有界等待排空完成，兑现「不丢尾部日志」；超时放弃（daemon 线程随 JVM 退出）
				thread.join(2_000);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	/** 一条待写入记录（入队时快照时间戳与目标；文件归属日期以实际写入当天为准） */
	private record Record(WorkspaceLayout.LogTarget target, LocalDateTime timestamp, String source, String method,
			String content) {
	}

	/** 内容过长时截断（仅用于告警消息，避免刷屏） */
	private static String abbreviate(String s, int max) {
		if (s == null || s.length() <= max) {
			return s;
		}
		return s.substring(0, max) + "...";
	}

}
