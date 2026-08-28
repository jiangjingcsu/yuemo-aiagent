package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MCP 同步客户端阻塞调用保护器 -- 将 {@link io.modelcontextprotocol.client.McpSyncClient} 的同步方法
 * 调用包装到虚拟线程上执行，规避 Reactor 禁止在 nio 事件循环线程上调用 {@code block()} 的限制。
 *
 * <p>
 * <b>问题背景</b>：项目使用 Spring WebFlux (Netty)，HTTP 请求在 {@code reactor-http-nio} 线程上处理。
 * {@code McpSyncClient} 内部用 {@code Mono.block()} 包装 {@code McpAsyncClient} 的异步调用， Reactor
 * 检测到 {@code block()} 在 nio 线程上执行时直接抛异常，导致 MCP 工具/资源拉取失败。
 * </p>
 *
 * <p>
 * <b>解决方式</b>：将 {@code McpSyncClient} 调用提交到虚拟线程执行，调用方通过 {@code Future.get()} 等待结果。
 * {@code Mono.block()} 在虚拟线程上执行（虚拟线程不是 non-blocking 线程，Reactor 检查通过）； nio 线程通过
 * {@code Future.get()} 等待（普通 JDK 阻塞，不是 Reactor 的 {@code block()}，不触发检查）； 虚拟线程阻塞不 pin
 * 载体线程。
 * </p>
 *
 * <p>
 * <b>使用场景</b>：仅用于可能被 {@code reactor-http-nio} 线程调用的 {@code McpSyncClient} 方法（如
 * {@code listTools}/{@code listResources}/{@code listResourceTemplates}/{@code readResource}）。
 * 已在虚拟线程上执行的方法（如 MCP 初始化时的 {@code fetchTools}/{@code fetchInstructions}）无需包装。
 * </p>
 */
public final class McpBlockingGuard {

	/**
	 * 虚拟线程执行器 -- 每次调用创建一个新虚拟线程，无池大小限制，适合阻塞 I/O。
	 * <p>
	 * ponytail: 用 {@code newThreadPerTaskExecutor} 而非线程池，虚拟线程创建/销毁开销极低（轻量用户态线程）， 无需复用。
	 * </p>
	 */
	private static final ExecutorService VIRTUAL_THREAD_EXECUTOR = Executors
		.newThreadPerTaskExecutor(Thread.ofVirtual().name("mcp-blocking-", 0).factory());

	private McpBlockingGuard() {
	}

	/**
	 * 在虚拟线程上执行可能触发 {@code Mono.block()} 的同步调用，调用方阻塞等待结果。
	 * <p>
	 * 虚拟线程上的 {@code block()} 不触发 Reactor 的 non-blocking 线程检查； 调用方的 {@code Future.get()}
	 * 是普通 JDK 阻塞，也不触发检查。 两层都不报错。
	 * </p>
	 * @param callable 包含 {@code McpSyncClient} 同步调用的可执行体
	 * @param <T> 返回类型
	 * @return callable 的返回值
	 * @throws RuntimeException callable 抛出的异常被解包后重新抛出
	 */
	public static <T> T callOnVirtualThread(Callable<T> callable) {
		try {
			return VIRTUAL_THREAD_EXECUTOR.submit(callable).get();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new RuntimeException("MCP 阻塞调用被中断", e);
		}
		catch (ExecutionException e) {
			Throwable cause = e.getCause();
			if (cause instanceof RuntimeException re) {
				throw re;
			}
			if (cause instanceof Error er) {
				throw er;
			}
			throw new RuntimeException(cause);
		}
	}

}
