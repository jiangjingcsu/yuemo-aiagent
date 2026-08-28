package com.yuemo.ai.chat.infrastructure.persistence;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.SessionEventTypes;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.domain.port.store.EventStore;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.mapper.SessionEventMapper;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * jsonl 事件流存储实现。
 * <p>
 * 实现 domain 层的 {@link EventStore} 端口。每个 session 使用一个事件文件：
 * </p>
 * <ul>
 * <li>主 session：&lt;sessionId&gt;.events.jsonl</li>
 * <li>子 session：&lt;parentSessionId&gt;/subagents/&lt;sessionId&gt;.events.jsonl</li>
 * </ul>
 * <p>
 * version 分配：从 {@code currentVersion + 1} 开始递增，与文件行号对应（version=行号）。
 * </p>
 * <p>
 * 路径定位：通过 {@link SessionPathCache} 反查 sessionId 对应的 workspaceId + parentSessionId，
 * 再按主/子路径分别 resolve。port 签名不携带 WorkspaceId，保持 domain 层纯净。
 * </p>
 * <p>
 * 写入策略：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["append(sessionId, events)"] --> B["sessionPathCache.lookupWorkspaceId + lookupParentSessionId"]
 *     B --> C["resolveEventsFile 定位事件文件（主/子路径分别）"]
 *     C --> D["loadMaxVersionFromFile 读最后一行 version"]
 *     D --> E["nextVersion = maxVersion + 1，循环递增分配 version"]
 *     E --> F["eventMapper.toLine 序列化每行"]
 *     F --> G["Files.write APPEND 追加写入"]
 * ```
 * @formatter:on
 * <p>
 * 并发控制：per-session {@link ReentrantLock} 串行化所有写操作（append / deleteByTurn /
 * truncateAtTurn / deleteBySession）， 保证「读 maxVersion + 分配 version + 追加写入」和
 * 「读全量 + 过滤 + 原子重写」这两类复合操作互斥， 避免并发 append 抢到相同 version、并发 BufferedWriter
 * 字节缓冲区交错导致行损坏。读操作（loadAfter / currentVersion）不加锁——BufferedReader.readLine
 * 按 \n 分割，append 单次 Files.write 一次写入完整行+\n，行级原子性天然保证不会读到半个事件。
 * </p>
 * <p>
 * 死锁分析：锁获取顺序为 EventStore 写锁 &gt; EventBus sink 锁（append 先释放写锁，publishBatch 后获取
 * sink 锁），无反向获取，故无死锁风险。
 * </p>
 * <p>
 * 读取策略：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     K["loadAfter(sessionId, afterVersion)"] --> L["sessionPathCache 反查路径"]
 *     L --> M["BufferedReader 流式读"]
 *     M --> N{"afterVersion <= 0?"}
 *     N -- 是 --> O["toEnvelopeFromLine 构造 envelope（含真实 version）"]
 *     N -- 否 --> P["跳过前 afterVersion 个非空行（只读取不解析）"]
 *     P --> O
 *
 *     Q["currentVersion(sessionId)"] --> R["读最后一行"]
 *     R --> S["extractSeq 提取 version"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public final class YuemoJsonlEventStore implements EventStore {

	private final SessionEventMapper eventMapper;

	private final SessionPathCache sessionPathCache;

	private final WorkspaceRepository workspaceRepository;

	/** WorkspaceId -> cwd 缓存（workspace.cwd 不可变，缓存永效，避免每次路径解析都读 workspaces.json） */
	private final Map<WorkspaceId, Path> cwdCache = new ConcurrentHashMap<>();

	/**
	 * per-session 写锁：sessionId -&gt; {@link ReentrantLock}。
	 * <p>
	 * 串行化同一 session 的所有写操作（append / deleteByTurn / truncateAtTurn / deleteBySession），
	 * 保证「读 maxVersion + 分配 version + 写入」与「读全量 + 过滤 + 原子重写」两类复合操作互斥。
	 * </p>
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本服务运行在虚拟线程池上，{@code synchronized}
	 * 在持锁阻塞时会 <b>pin</b> 虚拟线程到载体线程，浪费平台线程；{@link ReentrantLock} 不触发 pinning。
	 * </p>
	 * <p>
	 * ponytail: 锁对象不清理——session 删除后保留锁对象避免 race condition（清理后新 append 创建新锁， 旧 append
	 * 仍持有旧锁导致并发）。锁对象轻量，长期保留可接受。天花板：超长生命周期服务 + 海量 session 累积时内存增长，未来可改为 WeakHashMap 或
	 * Guava Striped&lt;Lock&gt;。
	 * </p>
	 */
	private final Map<SessionId, ReentrantLock> sessionWriteLocks = new ConcurrentHashMap<>();

	public YuemoJsonlEventStore(SessionEventMapper eventMapper, SessionPathCache sessionPathCache,
			WorkspaceRepository workspaceRepository) {
		this.eventMapper = eventMapper;
		this.sessionPathCache = sessionPathCache;
		this.workspaceRepository = workspaceRepository;
	}

	/**
	 * 获取 per-session 写锁（懒创建）。
	 * @param sessionId 会话 ID
	 * @return 该 session 的写锁
	 */
	private ReentrantLock getWriteLock(SessionId sessionId) {
		return sessionWriteLocks.computeIfAbsent(sessionId, k -> new ReentrantLock());
	}

	@Override
	public List<EventEnvelope> append(SessionId sessionId, List<SessionEvent> events) {
		if (events.isEmpty()) {
			return List.of();
		}
		ReentrantLock lock = getWriteLock(sessionId);
		lock.lock();
		try {
			WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
			SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
			Path cwd = cwdOf(wsId);
			Path eventsFile = resolveEventsFile(cwd, sessionId, parentSid);
			long nextVersion = loadMaxVersionFromFile(eventsFile, sessionId) + 1;
			List<EventEnvelope> envelopes = new ArrayList<>(events.size());
			List<String> lines = new ArrayList<>(events.size());
			for (SessionEvent event : events) {
				EventId eventId = EventId.create();
				EventEnvelope envelope = new EventEnvelope(eventId, event.type(), event, nextVersion, null);
				envelopes.add(envelope);
				lines.add(eventMapper.toLine(envelope));
				nextVersion++;
			}
			try {
				AtomicFileWriter.ensureDirectoryExists(eventsFile.getParent());
				Files.write(eventsFile, lines, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			}
			catch (IOException e) {
				throw new IllegalStateException("追加事件失败: " + sessionId, e);
			}
			return envelopes;
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public List<EventEnvelope> loadAfter(SessionId sessionId, Long afterVersion) {
		WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path cwd = cwdOf(wsId);
		Path eventsFile = resolveEventsFile(cwd, sessionId, parentSid);
		if (!Files.exists(eventsFile)) {
			return List.of();
		}
		long skipCount = (afterVersion == null || afterVersion <= 0) ? 0 : afterVersion;
		List<EventEnvelope> result = new ArrayList<>();
		try (BufferedReader reader = Files.newBufferedReader(eventsFile)) {
			// 跳过前 skipCount 个非空行（version=行号，只读取不解析，零 JSON 开销）
			long skipped = 0;
			while (skipped < skipCount) {
				String line = reader.readLine();
				if (line == null) {
					return result; // 文件行数不足，已到末尾
				}
				if (!line.isBlank()) {
					skipped++;
				}
			}
			// 读取剩余行并解析为 envelope
			String line;
			while ((line = reader.readLine()) != null) {
				if (!line.isBlank()) {
					result.add(eventMapper.toEnvelopeFromLine(line));
				}
			}
		}
		catch (IOException | UncheckedIOException e) {
			throw new IllegalStateException("读取事件失败: " + sessionId, e);
		}
		return result;
	}

	@Override
	public long currentVersion(SessionId sessionId) {
		WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path cwd = cwdOf(wsId);
		Path eventsFile = resolveEventsFile(cwd, sessionId, parentSid);
		return loadMaxVersionFromFile(eventsFile, sessionId);
	}

	@Override
	public void deleteBySession(SessionId sessionId) {
		ReentrantLock lock = getWriteLock(sessionId);
		lock.lock();
		try {
			Path eventsFile = resolveEventsFileBySessionId(sessionId);
			Path audioFile = resolveAudioFileBySessionId(sessionId);
			try {
				Files.deleteIfExists(eventsFile);
				Files.deleteIfExists(audioFile);
			}
			catch (IOException e) {
				throw new IllegalStateException("删除事件文件失败: " + sessionId, e);
			}
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public int deleteByTurn(SessionId sessionId, TurnId turnId) {
		if (turnId == null) {
			return 0;
		}
		ReentrantLock lock = getWriteLock(sessionId);
		lock.lock();
		try {
			Path eventsFile = resolveEventsFileBySessionId(sessionId);
			if (!Files.isRegularFile(eventsFile)) {
				return 0;
			}
			List<String> allLines = readAllNonBlankLines(eventsFile, sessionId);
			if (allLines.isEmpty()) {
				return 0;
			}

			// 构建 turn 归属索引（promptMessageId→turnId + stepId→turnId）
			TurnIndex index = buildTurnIndex(allLines);

			// 第二遍扫描：过滤掉属于该 turnId 的行
			List<String> keptLines = new ArrayList<>(allLines.size());
			int deleted = 0;
			for (String line : allLines) {
				if (belongsToTurn(line, turnId, index.messageToTurn(), index.stepToTurn())) {
					deleted++;
				}
				else {
					keptLines.add(line);
				}
			}

			if (deleted == 0) {
				return 0;
			}

			// 重写文件 + version 重排（剩余行从 1 重新连续编号）
			rewriteWithVersionRewrite(eventsFile, keptLines, sessionId);
			log.info("[EVENT-STORE] deleteByTurn: sessionId={} turnId={} deleted={} kept={}", sessionId, turnId,
					deleted, keptLines.size());
			return deleted;
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public List<EventEnvelope> appendAudio(SessionId sessionId, List<SessionEvent> audioEvents) {
		if (audioEvents.isEmpty()) {
			return List.of();
		}
		ReentrantLock lock = getWriteLock(sessionId);
		lock.lock();
		try {
			Path audioFile = resolveAudioFileBySessionId(sessionId);
			long nextVersion = loadMaxVersionFromFile(audioFile, sessionId) + 1;
			List<EventEnvelope> envelopes = new ArrayList<>(audioEvents.size());
			List<String> lines = new ArrayList<>(audioEvents.size());
			for (SessionEvent event : audioEvents) {
				EventId eventId = EventId.create();
				EventEnvelope envelope = new EventEnvelope(eventId, event.type(), event, nextVersion, null);
				envelopes.add(envelope);
				lines.add(eventMapper.toLine(envelope));
				nextVersion++;
			}
			try {
				AtomicFileWriter.ensureDirectoryExists(audioFile.getParent());
				Files.write(audioFile, lines, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			}
			catch (IOException e) {
				throw new IllegalStateException("追加音频事件失败: " + sessionId, e);
			}
			return envelopes;
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public List<EventEnvelope> loadAudioAfter(SessionId sessionId, Long afterVersion) {
		Path audioFile = resolveAudioFileBySessionId(sessionId);
		if (!Files.exists(audioFile)) {
			return List.of();
		}
		long skipCount = (afterVersion == null || afterVersion <= 0) ? 0 : afterVersion;
		List<EventEnvelope> result = new ArrayList<>();
		try (BufferedReader reader = Files.newBufferedReader(audioFile)) {
			long skipped = 0;
			while (skipped < skipCount) {
				String line = reader.readLine();
				if (line == null) {
					return result;
				}
				if (!line.isBlank()) {
					skipped++;
				}
			}
			String line;
			while ((line = reader.readLine()) != null) {
				if (!line.isBlank()) {
					result.add(eventMapper.toEnvelopeFromLine(line));
				}
			}
		}
		catch (IOException | UncheckedIOException e) {
			throw new IllegalStateException("读取音频事件失败: " + sessionId, e);
		}
		return result;
	}

	@Override
	public long audioCurrentVersion(SessionId sessionId) {
		Path audioFile = resolveAudioFileBySessionId(sessionId);
		return loadMaxVersionFromFile(audioFile, sessionId);
	}

	@Override
	public void deleteAudioBySession(SessionId sessionId) {
		ReentrantLock lock = getWriteLock(sessionId);
		lock.lock();
		try {
			Path audioFile = resolveAudioFileBySessionId(sessionId);
			try {
				Files.deleteIfExists(audioFile);
			}
			catch (IOException e) {
				throw new IllegalStateException("删除音频事件文件失败: " + sessionId, e);
			}
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public int truncateAtTurn(SessionId sessionId, TurnId turnId) {
		if (turnId == null) {
			return 0;
		}
		ReentrantLock lock = getWriteLock(sessionId);
		lock.lock();
		try {
			Path eventsFile = resolveEventsFileBySessionId(sessionId);
			if (!Files.isRegularFile(eventsFile)) {
				return 0;
			}
			List<String> allLines = readAllNonBlankLines(eventsFile, sessionId);
			if (allLines.isEmpty()) {
				return 0;
			}

			// 构建 turn 归属索引（同 deleteByTurn）
			TurnIndex index = buildTurnIndex(allLines);

			// 找到第一个属于该 turnId 的行号（0-based），保留前 N 行
			int truncateFromIndex = -1;
			for (int i = 0; i < allLines.size(); i++) {
				if (belongsToTurn(allLines.get(i), turnId, index.messageToTurn(), index.stepToTurn())) {
					truncateFromIndex = i;
					break;
				}
			}

			if (truncateFromIndex < 0) {
				return 0; // 该 turnId 不存在
			}

			List<String> keptLines = allLines.subList(0, truncateFromIndex);
			int deleted = allLines.size() - truncateFromIndex;

			// 截断文件。ponytail: 截断后保留的前 N 行 version 本就连续（1..N），
			// 理论上无需重排，但复用 rewriteWithVersionRewrite 保持实现统一（重排开销可接受，且避免新增不重排的写入方法）。
			rewriteWithVersionRewrite(eventsFile, keptLines, sessionId);
			log.info("[EVENT-STORE] truncateAtTurn: sessionId={} turnId={} deleted={} kept={}", sessionId, turnId,
					deleted, keptLines.size());
			return deleted;
		}
		finally {
			lock.unlock();
		}
	}

	// ============ 私有方法 ============

	/**
	 * 通过 sessionId 解析事件文件路径（统一入口，避免每个方法重复 lookupWorkspaceId/parentSessionId/cwd 三步）。
	 * @param sessionId 会话 ID
	 * @return 事件文件路径
	 */
	private Path resolveEventsFileBySessionId(SessionId sessionId) {
		WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path cwd = cwdOf(wsId);
		return resolveEventsFile(cwd, sessionId, parentSid);
	}

	/**
	 * 通过 sessionId 解析音频事件文件路径（独立于主事件文件）。
	 * @param sessionId 会话 ID
	 * @return 音频事件文件路径
	 */
	private Path resolveAudioFileBySessionId(SessionId sessionId) {
		WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path cwd = cwdOf(wsId);
		return WorkspaceLayout.resolveAudioFile(cwd, sessionId, parentSid);
	}

	/**
	 * 读取事件文件所有非空行。
	 * @param eventsFile 事件文件路径
	 * @param sessionId 会话 ID（仅用于错误日志）
	 * @return 非空行列表（按文件顺序）
	 */
	private List<String> readAllNonBlankLines(Path eventsFile, SessionId sessionId) {
		try {
			List<String> all = Files.readAllLines(eventsFile);
			List<String> nonBlank = new ArrayList<>(all.size());
			for (String line : all) {
				if (!line.isBlank()) {
					nonBlank.add(line);
				}
			}
			return nonBlank;
		}
		catch (IOException e) {
			throw new IllegalStateException("读取事件文件失败: " + sessionId, e);
		}
	}

	/**
	 * 判断一行事件是否属于指定 turnId。
	 * <p>
	 * 优先匹配 turnId 字段；其次通过 stepId→turnId 映射（TextStarted/ToolStarted 等只有 stepId 的事件）； 最后通过
	 * promptMessageId→turnId 映射（PromptAdmitted 没有 turnId 字段，但与 Prompted 共享
	 * promptMessageId）。
	 * </p>
	 * @param line JSON 行字符串
	 * @param turnId 目标 turnId
	 * @param messageToTurn promptMessageId→turnId 映射
	 * @param stepToTurn stepId→turnId 映射
	 * @return true 表示该行属于该 turnId
	 */
	private boolean belongsToTurn(String line, TurnId turnId, Map<PromptMessageId, TurnId> messageToTurn,
			Map<StepId, TurnId> stepToTurn) {
		String turnIdInLine = eventMapper.extractStringField(line, "turnId");
		if (turnIdInLine != null) {
			return turnId.value().equals(turnIdInLine);
		}
		String stepId = eventMapper.extractStringField(line, "stepId");
		if (stepId != null) {
			return turnId.equals(stepToTurn.get(StepId.of(stepId)));
		}
		String promptMessageId = eventMapper.extractStringField(line, "promptMessageId");
		if (promptMessageId != null) {
			return turnId.equals(messageToTurn.get(PromptMessageId.of(promptMessageId)));
		}
		return false;
	}

	/**
	 * 构建 turn 归属索引：promptMessageId→turnId（来自 Prompted）和 stepId→turnId（来自 StepStarted）映射。
	 * <p>
	 * ponytail: 抽取 deleteByTurn / truncateAtTurn 的公共扫描逻辑（原两段 22 行重复代码）。 用于归属只有 stepId 或只有
	 * promptMessageId 的事件行（无显式 turnId 字段的事件）。
	 * </p>
	 * @param allLines 事件文件所有非空行
	 * @return turn 归属索引
	 */
	private TurnIndex buildTurnIndex(List<String> allLines) {
		Map<PromptMessageId, TurnId> messageToTurn = new HashMap<>();
		Map<StepId, TurnId> stepToTurn = new HashMap<>();
		for (String line : allLines) {
			String type = eventMapper.extractStringField(line, "type");
			String turnIdInLine = eventMapper.extractStringField(line, "turnId");
			if (turnIdInLine == null) {
				continue;
			}
			TurnId turnId = TurnId.of(turnIdInLine);
			if (SessionEventTypes.PROMPTED.equals(type)) {
				String promptMessageId = eventMapper.extractStringField(line, "promptMessageId");
				if (promptMessageId != null) {
					messageToTurn.put(PromptMessageId.of(promptMessageId), turnId);
				}
			}
			else if (SessionEventTypes.STEP_STARTED.equals(type)) {
				String stepId = eventMapper.extractStringField(line, "stepId");
				if (stepId != null) {
					stepToTurn.put(StepId.of(stepId), turnId);
				}
			}
		}
		return new TurnIndex(messageToTurn, stepToTurn);
	}

	/**
	 * turn 归属索引（promptMessageId→turnId + stepId→turnId）。
	 */
	private record TurnIndex(Map<PromptMessageId, TurnId> messageToTurn, Map<StepId, TurnId> stepToTurn) {
	}

	/**
	 * 用给定行重写事件文件，并按 1..N 重新编号 seq（version 重排）。
	 * <p>
	 * keptLines 为空时删除事件文件（避免遗留空文件）。非空时用 {@link AtomicFileWriter#atomicWrite} 原子写入 （.tmp +
	 * ATOMIC_MOVE），避免 JVM 崩溃留下半截文件导致事件流损坏。
	 * </p>
	 * @param eventsFile 事件文件路径
	 * @param keptLines 保留的行（按顺序）
	 * @param sessionId 会话 ID（仅用于错误日志）
	 */
	private void rewriteWithVersionRewrite(Path eventsFile, List<String> keptLines, SessionId sessionId) {
		List<String> rewritten = new ArrayList<>(keptLines.size());
		long nextVersion = 1L;
		for (String line : keptLines) {
			rewritten.add(eventMapper.replaceSeq(line, nextVersion));
			nextVersion++;
		}
		try {
			if (rewritten.isEmpty()) {
				Files.deleteIfExists(eventsFile);
			}
			else {
				AtomicFileWriter.ensureDirectoryExists(eventsFile.getParent());
				// ponytail: 拼接为字符串后用 AtomicFileWriter 原子写入。
				// 用 System.lineSeparator() 保持与 append 的 Files.write(Iterable) 行为一致
				String lineSep = System.lineSeparator();
				String content = String.join(lineSep, rewritten) + lineSep;
				AtomicFileWriter.atomicWrite(eventsFile, content);
			}
		}
		catch (IOException e) {
			throw new IllegalStateException("重写事件文件失败: " + sessionId, e);
		}
	}

	/**
	 * 按 WorkspaceId 解析 cwd（带缓存）。
	 * <p>
	 * workspace.cwd 不可变，缓存永效，避免每次路径解析都读 workspaces.json。
	 * </p>
	 * @param workspaceId 工作区 ID
	 * @return 工作区主工作目录
	 */
	private Path cwdOf(WorkspaceId workspaceId) {
		if (workspaceId == null) {
			throw new IllegalArgumentException("工作区 ID 不能为空");
		}
		return cwdCache.computeIfAbsent(workspaceId, k -> {
			Workspace ws = workspaceRepository.findById(k).orElseThrow(() -> new IllegalStateException("工作区不存在: " + k));
			return ws.cwd();
		});
	}

	/**
	 * 根据 parentSessionId 解析事件文件路径。
	 * <p>
	 * 主 session：&lt;sessionId&gt;.events.jsonl 子 session：
	 * &lt;parentSessionId&gt;/subagents/&lt;sessionId&gt;.events.jsonl
	 * </p>
	 * @param cwd 工作区 cwd
	 * @param sessionId 会话 ID
	 * @param parentSessionId 父会话 ID（主 session 为 null）
	 * @return 事件文件路径
	 */
	private Path resolveEventsFile(Path cwd, SessionId sessionId, SessionId parentSessionId) {
		return WorkspaceLayout.resolveEventsFile(cwd, sessionId, parentSessionId);
	}

	/**
	 * 读取指定事件文件的最大 version（即最后一行的 seq）。
	 * <p>
	 * TODO: 暂时能用先不改这个鬼，先标记。 ponytail: 读取最后一行提取 version。 天花板：超大文件场景读取慢，未来可加尾部索引（offset
	 * 缓存）。
	 * </p>
	 * @param eventsFile 事件文件路径
	 * @param idForError 错误日志标识
	 * @return 最大 version；文件不存在或为空时返回 0
	 */
	private long loadMaxVersionFromFile(Path eventsFile, SessionId idForError) {
		if (!Files.exists(eventsFile)) {
			return 0L;
		}
		String lastLine = null;
		try (Stream<String> lines = Files.lines(eventsFile)) {
			var iter = lines.filter(line -> !line.isBlank()).iterator();
			while (iter.hasNext()) {
				lastLine = iter.next();
			}
		}
		catch (IOException | UncheckedIOException e) {
			throw new IllegalStateException("读取最大 version 失败: " + idForError, e);
		}
		return lastLine != null ? eventMapper.extractSeq(lastLine) : 0L;
	}

}
