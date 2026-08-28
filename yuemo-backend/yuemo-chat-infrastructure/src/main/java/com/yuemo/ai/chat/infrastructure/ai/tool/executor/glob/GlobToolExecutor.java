package com.yuemo.ai.chat.infrastructure.ai.tool.executor.glob;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.glob.GlobDecision;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionException;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.GlobOutput;
import com.yuemo.ai.chat.infrastructure.util.ToolScanConstants;

import lombok.extern.slf4j.Slf4j;

/**
 * Glob 文件查找工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link GlobDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.glob.GlobToolPolicy}
 * 决策产生），按 glob 模式递归匹配文件路径，跳过版本控制/构建产物/IDE 配置目录（{@link ToolScanConstants#SKIP_DIRS}）。
 * 使用虚拟线程并行遍历目录树——每个子目录派发为独立虚拟线程任务，既并行又能在遇到 SKIP_DIRS 时 跳过整个子树。
 * </p>
 *
 * <p>
 * <b>路径基准</b>：匹配基于相对 searchRoot 的路径（保证 pattern 语义与 opencode 一致）， 输出基于相对 cwd
 * 的路径（LLM 可直接用于 read 工具）。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（目录存在性检查、PathMatcher 构造、目录树遍历、文件匹配）， 不含任何领域决策逻辑
 * （参数校验、路径安全、glob 语法校验已在 domain 层完成）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(SearchFiles, ctx)"] --> B{"Files.exists(searchRoot)?"}
 *     B -- 否 --> B1["throw ToolExecutionException(TOOL_EXECUTION_FAILED, 搜索目录不存在)"]
 *     B -- 是 --> C{"Files.isDirectory(searchRoot)?"}
 *     C -- 否 --> C1["throw ToolExecutionException(TOOL_EXECUTION_FAILED, 搜索路径不是目录)"]
 *     C -- 是 --> D["构造 PathMatcher"]
 *     D --> E["parallelGlob: 虚拟线程池遍历"]
 *     E --> F{"matched.isEmpty()?"}
 *     F -- 是 --> F1["返回 text(未找到匹配文件) - 正常空结果，不是失败"]
 *     F -- 否 --> G["返回 ToolExecutionResult(GlobOutput, text)"]
 *     E -- IOException/InterruptedException --> H["throw ToolExecutionException"]
 *     E -- SecurityException --> I["throw ToolExecutionException(TOOL_PERMISSION_DENIED)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class GlobToolExecutor implements ToolExecutor<GlobDecision> {

	@Override
	public ToolType supportType() {
		return ToolType.GLOB;
	}

	/**
	 * 执行文件查找决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link GlobDecision} 的 sealed 子类型（当前仅
	 * {@link GlobDecision.SearchFiles}）。 Decision 自携带
	 * {@code cwd/searchRoot/rawPattern/rawPath/limit}，执行器无需回溯 {@code ToolCallRequest}。
	 * </p>
	 * @param decision 领域决策（携带 cwd/searchRoot/rawPattern/rawPath/limit）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(GlobDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case GlobDecision.SearchFiles s -> searchFiles(s, ctx);
		};
	}

	/**
	 * 文件查找：目录检查 → PathMatcher 构造 → 虚拟线程并行遍历 → 结构化输出。
	 * <p>
	 * <b>错误处理</b>：业务级失败（目录不存在/不是目录）与系统级异常（中断/权限拒绝）一律抛 {@link ToolExecutionException}，由
	 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter}
	 * 统一 catch 转换为 ToolEnded 失败事件。空结果（{@code matched.isEmpty()}）是正常控制流，保持
	 * {@link ToolExecutionResult#text(String)} 走 ToolEnded 成功事件。
	 * </p>
	 * @param d 查找决策（携带 cwd/searchRoot/rawPattern/rawPath/limit）
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 GlobOutput 结构化数据；空结果仅文本提示）
	 * @throws ToolExecutionException 业务级失败或系统级异常
	 */
	private ToolExecutionResult searchFiles(GlobDecision.SearchFiles d, ToolExecutionContext ctx) {
		Path cwd = d.cwd();
		Path searchRoot = d.searchRoot();
		String rawPattern = d.rawPattern();
		String rawPath = d.rawPath();
		int limit = d.limit();

		// F-1: 校验 searchRoot 存在且为目录（决策层未做 IO 检查，由 executor 处理）
		if (!Files.exists(searchRoot)) {
			throw new ToolExecutionException(ToolResultCode.EXECUTION_FAILED, "搜索目录不存在: " + rawPath);
		}
		if (!Files.isDirectory(searchRoot)) {
			throw new ToolExecutionException(ToolResultCode.EXECUTION_FAILED, "搜索路径不是目录: " + rawPath);
		}

		// F-2: 构造 PathMatcher（决策层仅做语法校验，此处构造用于实际匹配）
		PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + rawPattern);

		try {
			List<String> matched = parallelGlob(cwd, searchRoot, matcher, limit);

			// F-3: 空结果返回明确提示，避免 LLM 收到空字符串无法区分"没找到"还是"工具出错"
			// 注意：空结果不是失败，保持 successText 走 ToolEnded 成功事件
			if (matched.isEmpty()) {
				log.info("[GLOB] 未找到匹配文件: {}", rawPattern);
				return ToolExecutionResult.successText("未找到匹配文件");
			}
			String result = String.join("\n", matched);
			if (matched.size() >= limit) {
				result = result + "\n... (结果已截断，仅显示前 " + limit + " 条。建议用更具体的 path 或 pattern 缩小范围，或增大 limit 参数)";
			}
			log.info("[GLOB] 返回 {} 条结果（总匹配 {}，mode=content）", matched.size() < limit ? matched.size() : limit,
					matched.size());
			return ToolExecutionResult.success(new GlobOutput(rawPattern, matched),
					List.of(new ToolTextContent(result)));
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new ToolExecutionException(ToolResultCode.EXECUTION_FAILED, "查找被中断", e);
		}
		catch (SecurityException e) {
			throw new ToolExecutionException(ToolResultCode.PERMISSION_DENIED, e.getMessage(), e);
		}
	}

	/**
	 * 虚拟线程并行遍历目录树。
	 * <p>
	 * 每个子目录提交为独立虚拟线程任务（JDK 21 newVirtualThreadPerTaskExecutor）， 遇到 SKIP_DIRS
	 * 中的目录名直接跳过不递归（保留 walkFileTree 的 SKIP_SUBTREE 优势）， 达到 limit 后通过 AtomicBoolean
	 * 通知所有进行中的任务尽快停止。
	 * </p>
	 * <p>
	 * ponytail: 虚拟线程极轻量（几 KB 栈），上千目录也不会有内存压力。 多线程竞态下 matched 可能略超 limit，最终截断到精确 limit。
	 * </p>
	 * @param cwd 项目根目录（输出路径基准，结果相对此目录）
	 * @param searchRoot 搜索根目录（遍历起点，也是 glob 匹配基准）
	 * @param matcher glob PathMatcher
	 * @param limit 最大返回结果数
	 * @return 匹配的文件路径列表（相对 cwd，已截断到 limit）
	 * @throws InterruptedException 等待虚拟线程完成时被中断
	 */
	private List<String> parallelGlob(Path cwd, Path searchRoot, PathMatcher matcher, int limit)
			throws InterruptedException {
		try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
			ParallelGlobState state = new ParallelGlobState(cwd, searchRoot, matcher, limit, executor);
			state.pending.incrementAndGet();
			try {
				state.walk(searchRoot);
			}
			finally {
				if (state.pending.decrementAndGet() == 0) {
					state.latch.countDown();
				}
			}
			state.latch.await();
			// ponytail: ConcurrentLinkedQueue 无 subList 视图，先转 ArrayList 再截断到 limit
			List<String> result = new ArrayList<>(state.matched);
			return result.size() > limit ? new ArrayList<>(result.subList(0, limit)) : result;
		}
	}

	/**
	 * 并行遍历共享状态，封装虚拟线程池、结果收集、完成信号等并发控制状态。
	 * <p>
	 * 使用 AtomicInteger pending 计数器 + CountDownLatch 实现递归任务完成等待：
	 * <ul>
	 * <li>提交子任务前 incrementAndGet（保证 pending ≥ 实际运行任务数）</li>
	 * <li>子任务完成时 decrementAndGet，归零则 countDown latch</li>
	 * <li>根任务在 parallelGlob 中同步执行，完成后同样 decrement</li>
	 * </ul>
	 * 这避免了 try-with-resources close() 过早 shutdown 导致递归 submit 被拒绝的问题。
	 * </p>
	 */
	private static final class ParallelGlobState {

		/**
		 * 并发安全的结果收集队列。
		 * <p>
		 * 选 {@link ConcurrentLinkedQueue} 而非 {@code Collections.synchronizedList}： 本组件运行在
		 * tool-exec- 虚拟线程上，{@code synchronizedList} 内部用 synchronized 保护所有方法，虚拟线程持锁阻塞时会
		 * <b>pin</b> 到载体线程；{@link ConcurrentLinkedQueue} 基于 CAS 无锁实现，不触发 pinning。
		 * </p>
		 */
		final ConcurrentLinkedQueue<String> matched = new ConcurrentLinkedQueue<>();

		/**
		 * 已接受结果计数器，用于 add 前配额检查，避免并发下超出 limit。
		 */
		final AtomicInteger accepted = new AtomicInteger(0);

		final AtomicBoolean done = new AtomicBoolean(false);

		final AtomicInteger pending = new AtomicInteger(0);

		final CountDownLatch latch = new CountDownLatch(1);

		final Path cwd;

		final Path searchRoot;

		final PathMatcher matcher;

		final int limit;

		final ExecutorService executor;

		ParallelGlobState(Path cwd, Path searchRoot, PathMatcher matcher, int limit, ExecutorService executor) {
			this.cwd = cwd;
			this.searchRoot = searchRoot;
			this.matcher = matcher;
			this.limit = limit;
			this.executor = executor;
		}

		/**
		 * 递归遍历单个目录（根任务在主线程同步执行，子目录在虚拟线程中并行执行）。
		 * @param dir 当前遍历目录
		 */
		void walk(Path dir) {
			if (done.get()) {
				return;
			}
			try (Stream<Path> entries = Files.list(dir)) {
				for (Path entry : entries.toList()) {
					if (done.get()) {
						return;
					}
					if (Files.isDirectory(entry)) {
						// 跳过子树：SKIP_DIRS 中的目录不递归
						if (ToolScanConstants.SKIP_DIRS.contains(entry.getFileName().toString())) {
							continue;
						}
						// 先 increment 再 submit，避免子任务快速完成导致 pending 提前归零
						pending.incrementAndGet();
						executor.submit(() -> {
							try {
								walk(entry);
							}
							finally {
								if (pending.decrementAndGet() == 0) {
									latch.countDown();
								}
							}
						});
					}
					else if (Files.isRegularFile(entry)) {
						// 匹配用相对 searchRoot 的路径，保证 pattern 语义（如 *.java 只匹配 searchRoot
						// 直接子文件）
						Path relativeToSearchRoot = searchRoot.relativize(entry);
						if (matcher.matches(relativeToSearchRoot)) {
							// 用 AtomicInteger 配额控制，避免 ConcurrentLinkedQueue 并发下超出 limit
							if (accepted.getAndIncrement() < limit) {
								matched.add(toOutputPath(entry));
							}
							else {
								done.set(true);
								return;
							}
						}
					}
				}
			}
			catch (IOException e) {
				log.debug("[GLOB] 跳过目录: {}", dir, e);
			}
		}

		/**
		 * 把匹配的 entry 转成输出路径。
		 * <p>
		 * 同根（同盘符）且在 cwd 子树内时输出相对 cwd 的路径（LLM 可直接用于 read 工具，对齐 opencode）； 越出 cwd（相对路径以
		 * {@code ..} 开头，如搜索根为同盘符兄弟目录）或跨盘符时 （{@code cwd.relativize(entry)} 会抛
		 * {@link IllegalArgumentException}（"'other' has different root"））， 降级输出绝对路径。
		 * </p>
		 * @param entry 匹配到的文件路径
		 * @return 输出路径（正斜杠分隔）
		 */
		String toOutputPath(Path entry) {
			Path cwdRoot = cwd.getRoot();
			Path entryRoot = entry.getRoot();
			// ponytail: 跨盘符由权限 bypass 机制允许（READ_ONLY 工具），此处降级为绝对路径；
			// Windows 盘符可能大小写不同，用 equalsIgnoreCase 比较 root
			if (cwdRoot != null && entryRoot != null && cwdRoot.toString().equalsIgnoreCase(entryRoot.toString())) {
				String relative = cwd.relativize(entry).toString().replace('\\', '/');
				if (!relative.startsWith("../") && !relative.equals("..")) {
					return relative;
				}
			}
			return entry.toString().replace('\\', '/');
		}

	}

}
