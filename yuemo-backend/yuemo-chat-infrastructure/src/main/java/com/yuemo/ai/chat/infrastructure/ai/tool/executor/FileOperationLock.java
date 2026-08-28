package com.yuemo.ai.chat.infrastructure.ai.tool.executor;

import java.util.concurrent.locks.Lock;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import com.google.common.util.concurrent.Striped;

/**
 * 文件操作锁 -- 按文件路径 hash 分桶的 Striped<Lock>。
 * <p>
 * 串行化同一文件的读-改-写复合操作，解决并行工具写同一文件的 lost update。
 * </p>
 */
@Component
public class FileOperationLock {

	private final Striped<Lock> locks = Striped.lock(32);

	/** 在文件锁内执行有返回值的操作 */
	public <T> T withFileLock(String filePath, Supplier<T> action) {
		Lock lock = locks.get(filePath);
		lock.lock();
		try {
			return action.get();
		}
		finally {
			lock.unlock();
		}
	}

	/** 在文件锁内执行无返回值的操作 */
	public void withFileLock(String filePath, Runnable action) {
		withFileLock(filePath, () -> {
			action.run();
			return null;
		});
	}

}
