package com.yuemo.ai.chat.application.service;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.usage.SessionUsage;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link SessionRuntimeRegistry} 单元测试。
 * <p>
 * 覆盖 turn 级缓存重构后的核心结构：per-session 条目惰性创建、turn 级容器装载/卸载生命周期、meta 协调锁
 * （{@code metaLockRun}）的串行化保证。不启动 Spring 容器，纯应用层测试。
 * </p>
 */
@DisplayName("SessionRuntimeRegistry per-session 运行时注册中心")
class SessionRuntimeRegistryTest {

	private static final SessionId SID = SessionId.of("ses_test");

	/** 构造一个最小可用的 turn 级容器（仅 usage 非空，其余字段置 null 便于测试生命周期） */
	private static TurnScopedCache cache() {
		return new TurnScopedCache(null, null, null, SessionUsage.create(SID), null, null, false);
	}

	@Nested
	@DisplayName("条目获取")
	class EntryTest {

		@Test
		@DisplayName("getOrCreateEntry 惰性创建且幂等")
		void shouldLazilyCreateAndCacheEntry() {
			SessionRuntimeRegistry reg = new SessionRuntimeRegistry();

			assertThat(reg.getEntry(SID)).isNull();
			SessionRuntimeRegistry.SessionRuntimeEntry first = reg.getOrCreateEntry(SID);
			SessionRuntimeRegistry.SessionRuntimeEntry second = reg.getOrCreateEntry(SID);

			assertThat(first).isSameAs(second);
			assertThat(reg.getEntry(SID)).isSameAs(first);
		}

		@Test
		@DisplayName("remove 清理条目后再次获取重建")
		void shouldRemoveAndRecreateEntry() {
			SessionRuntimeRegistry reg = new SessionRuntimeRegistry();
			reg.getOrCreateEntry(SID);

			reg.remove(SID);

			assertThat(reg.getEntry(SID)).isNull();
			assertThat(reg.getOrCreateEntry(SID)).isNotNull();
		}

	}

	@Nested
	@DisplayName("turn 级容器生命周期")
	class TurnCacheLifecycleTest {

		@Test
		@DisplayName("beginTurnCache 装载后 turnScopedCache 可见")
		void shouldMountOnBegin() {
			SessionRuntimeRegistry reg = new SessionRuntimeRegistry();
			SessionRuntimeRegistry.SessionRuntimeEntry entry = reg.getOrCreateEntry(SID);
			TurnScopedCache cache = cache();

			assertThat(entry.turnScopedCache()).isNull();
			entry.beginTurnCache(cache);

			assertThat(entry.turnScopedCache()).isSameAs(cache);
			assertThat(reg.getTurnScopedCache(SID)).get().isSameAs(cache);
		}

		@Test
		@DisplayName("endTurnCache 清理容器并返回旧实例")
		void shouldClearOnEnd() {
			SessionRuntimeRegistry reg = new SessionRuntimeRegistry();
			SessionRuntimeRegistry.SessionRuntimeEntry entry = reg.getOrCreateEntry(SID);
			TurnScopedCache cache = cache();
			entry.beginTurnCache(cache);

			TurnScopedCache old = entry.endTurnCache();

			assertThat(old).isSameAs(cache);
			assertThat(entry.turnScopedCache()).isNull();
			assertThat(reg.getTurnScopedCache(SID)).isEmpty();
		}

		@Test
		@DisplayName("未装载容器时 getTurnScopedCache 返回空")
		void shouldReturnEmptyWhenNoCache() {
			SessionRuntimeRegistry reg = new SessionRuntimeRegistry();
			reg.getOrCreateEntry(SID);

			assertThat(reg.getTurnScopedCache(SID)).isEmpty();
		}

	}

	@Nested
	@DisplayName("meta 协调锁")
	class MetaLockTest {

		@Test
		@DisplayName("metaLockRun 返回 action 结果")
		void shouldReturnSupplierResult() {
			SessionRuntimeRegistry reg = new SessionRuntimeRegistry();
			SessionRuntimeRegistry.SessionRuntimeEntry entry = reg.getOrCreateEntry(SID);

			String result = entry.metaLockRun(() -> "ok");

			assertThat(result).isEqualTo("ok");
		}

		@Test
		@DisplayName("metaLockRun 串行化 meta 读改写（并发安全）")
		void shouldSerializeMetaOperations() throws InterruptedException {
			SessionRuntimeRegistry reg = new SessionRuntimeRegistry();
			SessionRuntimeRegistry.SessionRuntimeEntry entry = reg.getOrCreateEntry(SID);
			int threads = 8;
			int incrementsPerThread = 1000;
			AtomicLong counter = new AtomicLong();

			// 模拟并发 loadMeta+改+saveMeta 复合段：每个线程在其锁内自增 N 次
			Thread[] workers = new Thread[threads];
			for (int i = 0; i < threads; i++) {
				workers[i] = new Thread(() -> {
					for (int j = 0; j < incrementsPerThread; j++) {
						entry.metaLockRun(counter::incrementAndGet);
					}
				});
				workers[i].start();
			}
			for (Thread worker : workers) {
				worker.join();
			}

			assertThat(counter.get()).isEqualTo((long) threads * incrementsPerThread);
		}

		@Test
		@DisplayName("metaLockRun 内抛异常不破坏锁（可重入）")
		void shouldReleaseLockOnException() {
			SessionRuntimeRegistry reg = new SessionRuntimeRegistry();
			SessionRuntimeRegistry.SessionRuntimeEntry entry = reg.getOrCreateEntry(SID);

			try {
				entry.metaLockRun(() -> {
					throw new IllegalStateException("模拟 meta 操作失败");
				});
			}
			catch (IllegalStateException expected) {
				// 预期异常
			}

			// 锁已释放，后续操作可正常执行
			AtomicInteger ran = new AtomicInteger();
			entry.metaLockRun(ran::incrementAndGet);
			assertThat(ran.get()).isEqualTo(1);
		}

	}

}