package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.concurrent.locks.ReentrantLock;

import jakarta.annotation.PreDestroy;
import okhttp3.OkHttpClient;

/**
 * 可热更新 timeoutMs 的 OkHttp 客户端持有基类。
 * <p>
 * 封装 {@code volatile + 双重检测重建 + @PreDestroy 资源清理} 模式，消除
 * {@code BochaSearchProvider}/{@code SearXngSearchProvider}/{@code WebFetchToolExecutor}
 * 三处重复实现。OkHttpClient 的超时在构造时固化，运行时修改 {@code timeoutMs} 后需重建 client 才能生效，
 * 子类每次调用前传入当前生效的 timeoutMs 与 connectTimeoutCapMs，由基类比对缓存值决定是否重建。
 * </p>
 *
 * <p>
 * 双重检测重建流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["currentHttpClient(timeoutMs, connectCapMs)"] --> B{"httpClient != null<br/>且 cachedTimeoutMs == timeoutMs?"}
 *     B -- 是 --> C["返回缓存 client（无锁快路径）"]
 *     B -- 否 --> D["rebuildLock.lock() 进入临界区"]
 *     D --> E{"再次校验<br/>httpClient != null 且 cachedTimeoutMs == timeoutMs?"}
 *     E -- 是 --> C
 *     E -- 否 --> F["OkHttpClients.create 构造新 client"]
 *     F --> G["httpClient = newClient<br/>cachedTimeoutMs = timeoutMs"]
 *     G --> H["返回 newClient"]
 * ```
 * @formatter:on
 *
 * <p>
 * ponytail: 三处使用方构造逻辑完全一致，都调用 {@link OkHttpClients#create}，故基类不暴露抽象构造方法。
 * 天花板：并发首次重建会串行化，但 HTTP 调用本身是 IO 密集型，串行重建开销可忽略；运行时被替换的旧 client
 * 由 GC 回收，不主动清理（OkHttp client 量级低，泄漏风险可忽略），仅 Bean 销毁时统一清理当前持有的 client。
 * </p>
 * <p>
 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本组件被 {@code BochaSearchProvider}/
 * {@code SearXngSearchProvider}/{@code WebFetchToolExecutor} 继承，在 chat-stream 派生的
 * tool-exec- 虚拟线程上调用；{@code synchronized} 在持锁阻塞时会 <b>pin</b> 虚拟线程到载体线程，
 * {@link ReentrantLock} 不触发 pinning。
 * </p>
 */
public abstract class RefreshableHttpClient {

	/**
	 * 当前已构建的 OkHttpClient。volatile 保证可见性，双重检测下读取无需加锁。
	 */
	private volatile OkHttpClient httpClient;

	/**
	 * 当前 httpClient 对应的 timeoutMs 缓存值。初始 -1 表示尚未构建 client， 避免 0 是合法 timeoutMs
	 * 时的边界问题（首次调用必触发重建）。
	 */
	private volatile int cachedTimeoutMs = -1;

	/**
	 * client 重建互斥锁。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：详见类注释。
	 * </p>
	 */
	private final ReentrantLock rebuildLock = new ReentrantLock();

	/**
	 * 获取当前生效的 OkHttpClient（timeoutMs 变化时双重检测重建）。
	 * @param timeoutMs 本次调用期望的超时（毫秒）
	 * @param connectTimeoutCapMs 连接阶段超时上限（毫秒，0/负值时由 {@link OkHttpClients} 兜底）
	 * @return 当前生效的 OkHttpClient
	 */
	protected final OkHttpClient currentHttpClient(int timeoutMs, int connectTimeoutCapMs) {
		OkHttpClient client = this.httpClient;
		if (client != null && this.cachedTimeoutMs == timeoutMs) {
			return client;
		}
		rebuildLock.lock();
		try {
			if (this.httpClient != null && this.cachedTimeoutMs == timeoutMs) {
				return this.httpClient;
			}
			OkHttpClient newClient = OkHttpClients.create(timeoutMs, connectTimeoutCapMs);
			this.httpClient = newClient;
			this.cachedTimeoutMs = timeoutMs;
			return newClient;
		}
		finally {
			rebuildLock.unlock();
		}
	}

	/**
	 * 清理当前 OkHttpClient 资源（连接池 + 调度线程池），由 Spring 容器销毁时调用。
	 * <p>
	 * 子类无需重复实现，继承即自动获得资源清理能力（修复 BochaSearchProvider/SearXngSearchProvider 缺失 @PreDestroy
	 * 的资源泄漏）。
	 * </p>
	 */
	@PreDestroy
	public void destroy() {
		OkHttpClient client = this.httpClient;
		if (client != null) {
			client.dispatcher().executorService().shutdown();
			client.connectionPool().evictAll();
		}
	}

}
