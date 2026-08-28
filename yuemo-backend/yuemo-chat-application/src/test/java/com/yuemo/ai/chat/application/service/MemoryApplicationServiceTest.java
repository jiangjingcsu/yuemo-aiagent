package com.yuemo.ai.chat.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.MemoryRecallResult;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.Prompted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEventTypes;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.store.EventStore;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveRequest;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveResult;
import com.yuemo.ai.chat.domain.port.memory.MemoryRecaller;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;

/**
 * {@link MemoryApplicationService} 单元测试（mock 仓储与召回器）。
 * <p>
 * 对齐设计文档：
 * <ul>
 * <li>§6.2 查重三档决策：&gt;0.92 新建并取代（ADD-only）/ 0.85~0.92 灰色区新建 / &lt;0.85 新建</li>
 * <li>§6.5 召回范围规则：自动召回排除对话历史类</li>
 * <li>§7.3 生命周期：保留评分归档（importance &gt;= 0.9 豁免）、过期删除清理</li>
 * <li>§5.2 作用域校验：PROJECT 必填 workspaceId、SESSION 必填 sessionId</li>
 * </ul>
 * </p>
 */
@DisplayName("MemoryApplicationService 记忆应用服务")
class MemoryApplicationServiceTest {

	private static final MemoryMetadata META = MemoryMetadata.create(Map.of(), "MANUAL", null, null, Map.of());

	private static final SaveRequest REQ = new SaveRequest("用户偏好中文注释", MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL,
			null, null, List.of(), "MANUAL");

	/** 构造 ACTIVE 记忆 */
	private static Memory activeMemory(String content, float importance) {
		Instant now = Instant.now();
		return Memory.rebuild(MemoryId.generate(), content, MemoryType.REFERENCE, MemoryScope.GLOBAL, META,
				now.minus(10, ChronoUnit.DAYS), now.minus(5, ChronoUnit.DAYS), now.minus(1, ChronoUnit.DAYS), 0,
				MemoryStatus.ACTIVE, importance, null);
	}

	/** 构造指定状态的记忆 */
	private static Memory memoryOf(MemoryStatus status, float importance, Instant lastAccessedAt, Instant updatedAt) {
		return Memory.rebuild(MemoryId.generate(), "内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META,
				Instant.now().minus(30, ChronoUnit.DAYS), updatedAt, lastAccessedAt, 0, status, importance, null);
	}

	/** 构造指定类型与状态的 SESSION 作用域记忆（级联清理用） */
	private static Memory sessionMemory(MemoryType type, MemoryStatus status) {
		return Memory.rebuild(MemoryId.generate(), "[压缩摘要] 会话内容", type, MemoryScope.SESSION, META,
				Instant.now().minus(1, ChronoUnit.DAYS), Instant.now(), Instant.now(), 0, status, 0.4f, null);
	}

	/** 打桩 mutate：模拟仓储原子读-改-写 —— 对记忆应用变更函数并返回结果（变更函数返回 null 视为不存在） */
	private static void stubMutate(MemoryRepository repository, Memory memory) {
		when(repository.mutate(eq(memory.id()), any())).thenAnswer(inv -> {
			UnaryOperator<Memory> mutator = inv.getArgument(1);
			return Optional.ofNullable(mutator.apply(memory));
		});
	}

	/** 构造经绑定服务访问仓储/召回器的服务实例：mock 绑定服务，repository()/recaller() 分别返回给定实现 */
	private static MemoryBindingService binderOf(MemoryRepository repository, MemoryRecaller recaller) {
		MemoryBindingService binder = mock(MemoryBindingService.class);
		when(binder.repository()).thenReturn(repository);
		when(binder.recaller()).thenReturn(recaller);
		return binder;
	}

	@Nested
	@DisplayName("save 查重三档决策")
	class SaveDedupTest {

		@Test
		void 相似度超过092且命中ACTIVE记忆时新建并取代() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			Memory existing = activeMemory("旧内容", 0.7f);
			when(repository.maxSimilarity(any())).thenReturn(0.95f);
			when(repository.search(any())).thenReturn(List.of(existing));
			AtomicReference<Memory> mutated = new AtomicReference<>();
			when(repository.mutate(eq(existing.id()), any())).thenAnswer(inv -> {
				UnaryOperator<Memory> mutator = inv.getArgument(1);
				Memory m = mutator.apply(existing);
				mutated.set(m);
				return Optional.ofNullable(m);
			});

			SaveResult result = service.save(REQ);

			// ADD-only 取代：新建承载新事实（返回新 id），旧记忆标记 SUPERSEDED 携带指针（不覆盖旧内容）
			assertThat(result.action()).isEqualTo(SaveResult.Action.SUPERSEDED);
			assertThat(result.memoryId()).isNotEqualTo(existing.id().value());
			ArgumentCaptor<Memory> savedCaptor = ArgumentCaptor.forClass(Memory.class);
			verify(repository).save(savedCaptor.capture());
			assertThat(savedCaptor.getValue().content()).isEqualTo(REQ.content());
			// 旧记忆经原子 mutate 标记被取代，指针指向新记忆
			assertThat(mutated.get().status()).isEqualTo(MemoryStatus.SUPERSEDED);
			assertThat(mutated.get().supersededBy()).isEqualTo(result.memoryId());
			assertThat(mutated.get().content()).isEqualTo("旧内容");
		}

		@Test
		void 相似度超过092但命中DELETED记忆时新建不复活() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			Memory deleted = memoryOf(MemoryStatus.DELETED, 0.7f, Instant.now().minus(1, ChronoUnit.DAYS),
					Instant.now().minus(1, ChronoUnit.DAYS));
			when(repository.maxSimilarity(any())).thenReturn(0.95f);
			when(repository.search(any())).thenReturn(List.of(deleted));

			SaveResult result = service.save(REQ);

			// 已删除记忆不参与查重合并 → 新建（防复活）
			assertThat(result.action()).isEqualTo(SaveResult.Action.CREATE);
			assertThat(result.memoryId()).isNotEqualTo(deleted.id().value());
		}

		@Test
		void 灰色区相似度新建() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			when(repository.maxSimilarity(any())).thenReturn(0.88f);

			SaveResult result = service.save(REQ);

			assertThat(result.action()).isEqualTo(SaveResult.Action.CREATE);
		}

		@Test
		void 低相似度直接新建() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			when(repository.maxSimilarity(any())).thenReturn(0.5f);

			SaveResult result = service.save(REQ);

			assertThat(result.action()).isEqualTo(SaveResult.Action.CREATE);
			assertThat(result.memoryId()).startsWith("mem_");
		}

		@Test
		void 相似度计算失败时按新建处理() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			// maxSimilarity 失败返回 0 → 新建
			when(repository.maxSimilarity(any())).thenReturn(0.0f);

			SaveResult result = service.save(REQ);

			assertThat(result.action()).isEqualTo(SaveResult.Action.CREATE);
		}

		@Test
		void 查重查询限定同命名空间() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			when(repository.maxSimilarity(any())).thenReturn(0.5f);

			service.save(new SaveRequest("决策", MemoryType.PROJECT_DECISION, MemoryScope.PROJECT, WS, null, List.of(),
					"MANUAL"));

			// 查重查询与保存请求同命名空间：scope + workspaceId + ACTIVE，
			// 防止跨项目/跨作用域的相似记忆被误判为重复
			ArgumentCaptor<MemoryQuery> captor = ArgumentCaptor.forClass(MemoryQuery.class);
			verify(repository).maxSimilarity(captor.capture());
			MemoryQuery query = captor.getValue();
			assertThat(query.scopes()).containsExactly(MemoryScope.PROJECT);
			assertThat(query.statuses()).containsExactly(MemoryStatus.ACTIVE);
			assertThat(query.workspaceId()).isEqualTo("550e8400-e29b-41d4-a716-446655440000");
			assertThat(query.sessionId()).isNull();
		}

		@Test
		void 取代时旧记忆内容与归属不被改写() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			// 原记忆归属工作区 ws-A；新保存请求为 GLOBAL 且未绑定工作区（查重过滤省略 workspaceId 仍可命中）
			MemoryMetadata metaA = MemoryMetadata.create(Map.of(), "MANUAL", "ws-A", null, Map.of());
			Instant now = Instant.now();
			Memory existing = Memory.rebuild(MemoryId.generate(), "旧内容", MemoryType.REFERENCE, MemoryScope.GLOBAL,
					metaA, now.minus(10, ChronoUnit.DAYS), now.minus(5, ChronoUnit.DAYS), now.minus(1, ChronoUnit.DAYS),
					0, MemoryStatus.ACTIVE, 0.7f, null);
			when(repository.maxSimilarity(any())).thenReturn(0.95f);
			when(repository.search(any())).thenReturn(List.of(existing));
			AtomicReference<Memory> mutated = new AtomicReference<>();
			when(repository.mutate(eq(existing.id()), any())).thenAnswer(inv -> {
				UnaryOperator<Memory> mutator = inv.getArgument(1);
				Memory m = mutator.apply(existing);
				mutated.set(m);
				return Optional.ofNullable(m);
			});

			SaveResult result = service.save(REQ);

			assertThat(result.action()).isEqualTo(SaveResult.Action.SUPERSEDED);
			// 旧记忆仅被标记取代：内容与归属原样保留（不因取代被改写，防止跨域污染）
			assertThat(mutated.get().metadata().workspaceId()).isEqualTo("ws-A");
			assertThat(mutated.get().content()).isEqualTo("旧内容");
		}

	}

	@Nested
	@DisplayName("save 参数校验")
	class SaveValidationTest {

		@Test
		void 空内容拒绝() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			assertThatThrownBy(() -> service
				.save(new SaveRequest(" ", MemoryType.REFERENCE, MemoryScope.GLOBAL, null, null, List.of(), "MANUAL")))
				.isInstanceOf(IllegalArgumentException.class);
			// 校验失败不触达查重
			verify(repository, never()).maxSimilarity(any());
		}

		@Test
		void PROJECT作用域必填workspaceId() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			assertThatThrownBy(() -> service.save(new SaveRequest("决策", MemoryType.PROJECT_DECISION,
					MemoryScope.PROJECT, null, null, List.of(), "MANUAL")))
				.isInstanceOf(IllegalArgumentException.class);
		}

		@Test
		void SESSION作用域必填sessionId() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			assertThatThrownBy(() -> service.save(new SaveRequest("摘要", MemoryType.SESSION_SUMMARY, MemoryScope.SESSION,
					null, null, List.of(), "MANUAL")))
				.isInstanceOf(IllegalArgumentException.class);
		}

	}

	@Nested
	@DisplayName("GLOBAL 记忆全局归属")
	class GlobalScopeTest {

		private MemoryApplicationService newService(MemoryRepository repository) {
			return new MemoryApplicationService(binderOf(repository, mock(MemoryRecaller.class)),
					mock(EventStore.class), mock(BusinessConfigPort.class));
		}

		@Test
		void GLOBAL记忆保存时剥离工作区与会话归属() {
			MemoryRepository repository = mock(MemoryRepository.class);
			when(repository.maxSimilarity(any())).thenReturn(0.0f);
			MemoryApplicationService service = newService(repository);

			// 调用方即使携带 workspaceId/sessionId，GLOBAL 记忆也不得绑定归属（全局共享，防隔离到单工作区）
			service.save(new SaveRequest("用户偏好中文注释", MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL, WS,
					SessionId.of("ses_1"), List.of(), "MANUAL"));

			ArgumentCaptor<Memory> captor = ArgumentCaptor.forClass(Memory.class);
			verify(repository).save(captor.capture());
			Memory saved = captor.getValue();
			assertThat(saved.metadata().workspaceId()).isNull();
			assertThat(saved.metadata().sessionId()).isNull();
		}

		@Test
		void GLOBAL记忆查重查询不携带工作区与会话() {
			MemoryRepository repository = mock(MemoryRepository.class);
			when(repository.maxSimilarity(any())).thenReturn(0.0f);
			MemoryApplicationService service = newService(repository);

			service.save(new SaveRequest("用户偏好中文注释", MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL, WS,
					SessionId.of("ses_1"), List.of(), "MANUAL"));

			// 查重限定 GLOBAL 全量（不携带 workspaceId/sessionId），保证跨工作区可去重
			ArgumentCaptor<MemoryQuery> captor = ArgumentCaptor.forClass(MemoryQuery.class);
			verify(repository).maxSimilarity(captor.capture());
			MemoryQuery query = captor.getValue();
			assertThat(query.scopes()).containsExactly(MemoryScope.GLOBAL);
			assertThat(query.workspaceId()).isNull();
			assertThat(query.sessionId()).isNull();
		}

	}

	/** 测试用固定工作区 UUID（值对象要求合法 UUID） */
	private static final WorkspaceId WS = WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000");

	@Nested
	@DisplayName("召回范围规则")
	class RecallScopeTest {

		@Test
		void Agent主动查询包含对话历史类且限定当前工作区() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			when(recaller.recall(any())).thenAnswer(inv -> {
				var q = inv.getArgument(0, MemoryQuery.class);
				assertThat(q.excludeSessionTypes()).isFalse();
				// 带工作区上下文：召回范围限定 GLOBAL + 当前工作区，防止跨项目泄漏
				assertThat(q.workspaceId()).isEqualTo("550e8400-e29b-41d4-a716-446655440000");
				assertThat(q.includeGlobal()).isTrue();
				return new MemoryRecallResult(List.of(), null);
			});

			service.recallForAgent("查询", WS, 10);

			verify(recaller).recall(any());
		}

		@Test
		void Agent主动查询无工作区上下文时退化为全库() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			when(recaller.recall(any())).thenAnswer(inv -> {
				var q = inv.getArgument(0, MemoryQuery.class);
				assertThat(q.workspaceId()).isNull();
				assertThat(q.includeGlobal()).isFalse();
				return new MemoryRecallResult(List.of(), null);
			});

			service.recallForAgent("查询", null, 10);

			verify(recaller).recall(any());
		}

	}

	@Nested
	@DisplayName("CRUD 操作")
	class CrudTest {

		@Test
		void update更新内容与重要性并入库() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			Memory existing = activeMemory("旧内容", 0.5f);
			stubMutate(repository, existing);

			Optional<Memory> result = service.update(existing.id().value(), "新内容", 0.9f);

			assertThat(result).isPresent();
			assertThat(result.get().content()).isEqualTo("新内容");
			assertThat(result.get().importance()).isEqualTo(0.9f);
			// 原子读-改-写入库，不再单独走 save
			verify(repository).mutate(eq(existing.id()), any());
			verify(repository, never()).save(any());
		}

		@Test
		void update不存在返回empty() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			when(repository.findById(any())).thenReturn(Optional.empty());

			assertThat(service.update("mem_none", "内容", null)).isEmpty();
		}

		@Test
		void softDelete归档并入库() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			Memory existing = activeMemory("内容", 0.5f);
			stubMutate(repository, existing);

			service.softDelete(existing.id().value());

			assertThat(existing.status()).isEqualTo(MemoryStatus.DELETED);
			// 软删除经原子 mutate 入库，不再单独走 save
			verify(repository).mutate(eq(existing.id()), any());
			verify(repository, never()).save(any());
		}

		@Test
		void restore恢复并入库() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			Memory existing = memoryOf(MemoryStatus.ARCHIVED, 0.5f, Instant.now(), Instant.now());
			stubMutate(repository, existing);

			service.restore(existing.id().value());

			assertThat(existing.status()).isEqualTo(MemoryStatus.ACTIVE);
			// 恢复经原子 mutate 入库，不再单独走 save
			verify(repository).mutate(eq(existing.id()), any());
			verify(repository, never()).save(any());
		}

		@Test
		void purge物理删除() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			MemoryId id = MemoryId.generate();

			service.purge(id.value());

			verify(repository).delete(id);
		}

		@Test
		void searchByKeyword空关键词返回空列表() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			assertThat(service.searchByKeyword("  ", null, null, null, 10, null)).isEmpty();
			verify(repository, never()).search(any());
		}

	}

	@Nested
	@DisplayName("生命周期管理")
	class LifecycleTest {

		@Test
		void 保留评分低于阈值且闲置超时归档() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			Instant now = Instant.now();
			// 低重要 + 70 天未访问 → score < 0.2
			Memory low = memoryOf(MemoryStatus.ACTIVE, 0.4f, now.minus(70, ChronoUnit.DAYS),
					now.minus(70, ChronoUnit.DAYS));
			// importance >= 0.9 豁免
			Memory high = memoryOf(MemoryStatus.ACTIVE, 0.95f, now.minus(70, ChronoUnit.DAYS),
					now.minus(70, ChronoUnit.DAYS));
			// 未超过 30 天闲置
			Memory recent = memoryOf(MemoryStatus.ACTIVE, 0.4f, now.minus(5, ChronoUnit.DAYS),
					now.minus(5, ChronoUnit.DAYS));
			// 已归档跳过
			Memory archived = memoryOf(MemoryStatus.ARCHIVED, 0.4f, now.minus(70, ChronoUnit.DAYS),
					now.minus(70, ChronoUnit.DAYS));
			when(repository.listAll()).thenReturn(List.of(low, high, recent, archived));

			int archivedCount = service.recalculateAndArchive(0.2f, 30, 0.9f);

			assertThat(archivedCount).isEqualTo(1);
			assertThat(low.status()).isEqualTo(MemoryStatus.ARCHIVED);
			assertThat(high.status()).isEqualTo(MemoryStatus.ACTIVE);
			assertThat(recent.status()).isEqualTo(MemoryStatus.ACTIVE);
			assertThat(archived.status()).isEqualTo(MemoryStatus.ARCHIVED);
		}

		@Test
		void 过期删除记忆物理清理() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));

			Instant now = Instant.now();
			Memory oldDeleted = memoryOf(MemoryStatus.DELETED, 0.5f, now, now.minus(20, ChronoUnit.DAYS));
			Memory recentDeleted = memoryOf(MemoryStatus.DELETED, 0.5f, now, now.minus(5, ChronoUnit.DAYS));
			Memory active = memoryOf(MemoryStatus.ACTIVE, 0.5f, now, now);
			when(repository.listAll()).thenReturn(List.of(oldDeleted, recentDeleted, active));

			int purged = service.purgeExpiredDeleted(14);

			assertThat(purged).isEqualTo(1);
			verify(repository).delete(oldDeleted.id());
			verify(repository, never()).delete(recentDeleted.id());
			verify(repository, never()).delete(active.id());
		}

		@Test
		void countByAllStatuses透传统计() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			when(repository.countByAllStatuses()).thenReturn(Map.of("ACTIVE", 3L, "ARCHIVED", 1L, "DELETED", 2L));

			var stats = service.countByAllStatuses();

			assertThat(stats).containsEntry("ACTIVE", 3L);
			assertThat(stats).containsEntry("ARCHIVED", 1L);
			verify(repository, times(1)).countByAllStatuses();
		}

		@Test
		void 会话记忆级联清理物理删除全部会话记忆() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			// 不限状态：ACTIVE 与 SUPERSEDED 的会话记忆都是孤儿，一并物理删
			Memory activeSummary = sessionMemory(MemoryType.SESSION_SUMMARY, MemoryStatus.ACTIVE);
			Memory supersededInsight = sessionMemory(MemoryType.SESSION_INSIGHT, MemoryStatus.SUPERSEDED);
			when(repository.listAll(any(MemoryQuery.class))).thenReturn(List.of(activeSummary, supersededInsight));

			int purged = service.purgeSessionMemories(SessionId.of("ses_del"));

			assertThat(purged).isEqualTo(2);
			verify(repository).delete(activeSummary.id());
			verify(repository).delete(supersededInsight.id());
		}

		@Test
		void 会话记忆级联清理查询条件限定会话作用域双类型() {
			MemoryRepository repository = mock(MemoryRepository.class);
			MemoryRecaller recaller = mock(MemoryRecaller.class);
			MemoryApplicationService service = new MemoryApplicationService(binderOf(repository, recaller),
					mock(EventStore.class), mock(BusinessConfigPort.class));
			when(repository.listAll(any(MemoryQuery.class))).thenReturn(List.of());
			ArgumentCaptor<MemoryQuery> captor = ArgumentCaptor.forClass(MemoryQuery.class);

			service.purgeSessionMemories(SessionId.of("ses_del"));

			verify(repository).listAll(captor.capture());
			MemoryQuery query = captor.getValue();
			assertThat(query.sessionId()).isEqualTo("ses_del");
			assertThat(query.types()).containsExactlyInAnyOrder(MemoryType.SESSION_SUMMARY, MemoryType.SESSION_INSIGHT);
			assertThat(query.scopes()).containsExactly(MemoryScope.SESSION);
			assertThat(query.statuses()).isNull(); // 不限状态，孤儿全清
		}

	}

	@Nested
	@DisplayName("searchSessionHistory 会话历史检索")
	class SearchSessionHistoryTest {

		/** 测试用固定会话 ID */
		private static final SessionId SES = SessionId.of("ses_1");

		/** 构造一条用户消息类型的事件信封（Prompted → SessionProjector 会投影为 UserMessage） */
		private static EventEnvelope promptEnv(String turn, String text) {
			Instant now = Instant.now();
			Prompted prompted = Prompted.of(SessionId.of("ses_1"), TurnId.of(turn), PromptMessageId.of("msg_" + turn),
					text, now);
			return new EventEnvelope(EventId.create(), SessionEventTypes.PROMPTED, prompted, 1L, null);
		}

		private static MemoryApplicationService newService(EventStore eventStore) {
			return new MemoryApplicationService(binderOf(mock(MemoryRepository.class), mock(MemoryRecaller.class)),
					eventStore, mock(BusinessConfigPort.class));
		}

		@Test
		void 按命中关键词数降序召回() {
			EventStore eventStore = mock(EventStore.class);
			MemoryApplicationService service = newService(eventStore);
			// 消息1命中 1 个关键词（Jackson），消息2命中 2 个关键词（Jackson + 3.x）
			when(eventStore.loadAfter(any(), any())).thenReturn(
					List.of(promptEnv("turn_1", "我们决定使用 Jackson 库统一序列化"), promptEnv("turn_2", "Jackson 3.x 是最终选定的版本")));

			var hits = service.searchSessionHistory("Jackson 3.x", SES, 10);

			assertThat(hits).hasSize(2);
			// 命中更多关键词的消息排前
			assertThat(hits.get(0).content()).isEqualTo("Jackson 3.x 是最终选定的版本");
			assertThat(hits.get(1).content()).isEqualTo("我们决定使用 Jackson 库统一序列化");
		}

		@Test
		void topK截断时保留命中最多者() {
			EventStore eventStore = mock(EventStore.class);
			MemoryApplicationService service = newService(eventStore);
			when(eventStore.loadAfter(any(), any())).thenReturn(
					List.of(promptEnv("turn_1", "我们决定使用 Jackson 库统一序列化"), promptEnv("turn_2", "Jackson 3.x 是最终选定的版本")));

			var hits = service.searchSessionHistory("Jackson 3.x", SES, 1);

			assertThat(hits).hasSize(1);
			assertThat(hits.get(0).content()).isEqualTo("Jackson 3.x 是最终选定的版本");
		}

		@Test
		void 空查询或空会话返回空() {
			MemoryApplicationService service = newService(mock(EventStore.class));

			assertThat(service.searchSessionHistory("  ", SES, 5)).isEmpty();
			assertThat(service.searchSessionHistory("Jackson", null, 5)).isEmpty();
		}

		@Test
		void 无历史事件返回空() {
			EventStore eventStore = mock(EventStore.class);
			when(eventStore.loadAfter(any(), any())).thenReturn(List.of());

			var hits = newService(eventStore).searchSessionHistory("Jackson", SES, 5);

			assertThat(hits).isEmpty();
		}

		@Test
		void eventStoreLoadAfter异常时降级为返回空() {
			EventStore eventStore = mock(EventStore.class);
			when(eventStore.loadAfter(any(), any())).thenThrow(new RuntimeException("事件流不可用"));

			var hits = newService(eventStore).searchSessionHistory("Jackson", SES, 5);

			assertThat(hits).isEmpty();
		}

	}

	@Nested
	@DisplayName("repairCompactionSummaries 存量压缩摘要修复")
	class RepairCompactionSummariesTest {

		/** 打桩 configPort 仅携带 compactionSummaryMaxChars */
		private static BusinessConfigPort stubConfig(Integer maxChars) {
			BusinessConfigPort port = mock(BusinessConfigPort.class);
			MemorySection memory = new MemorySection(null, null, null, null, null, null, null, maxChars, null, null,
					null);
			when(port.current())
				.thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));
			return port;
		}

		/** 构造超长 SESSION_SUMMARY（ACTIVE）记忆 */
		private static Memory longSummaryMemory() {
			return Memory.rebuild(MemoryId.generate(), "[压缩摘要] " + "长".repeat(500) + "\n[compactionId: c_old]",
					MemoryType.SESSION_SUMMARY, MemoryScope.SESSION, META, Instant.now().minus(1, ChronoUnit.DAYS),
					Instant.now(), Instant.now(), 0, MemoryStatus.ACTIVE, 0.4f, null);
		}

		@Test
		void 超限摘要记忆被截断且保留指针() {
			MemoryRepository repository = mock(MemoryRepository.class);
			Memory memory = longSummaryMemory();
			stubMutate(repository, memory);
			when(repository.listAll(any())).thenReturn(List.of(memory));
			MemoryApplicationService service = new MemoryApplicationService(
					binderOf(repository, mock(MemoryRecaller.class)), mock(EventStore.class), stubConfig(50));

			int repaired = service.repairCompactionSummaries();

			assertThat(repaired).isEqualTo(1);
			// 截断后主体恰好 50 字符 + 传入的指针得到保留
			assertThat(memory.content())
				.isEqualTo("[压缩摘要] " + "长".repeat(50) + "\n……（摘要过长已截断，完整摘要以消息历史为准）\n[compactionId: c_old]");
		}

		@Test
		void 未超限或配置缺失时零修复() {
			MemoryRepository repository = mock(MemoryRepository.class);
			Memory memory = longSummaryMemory();
			when(repository.listAll(any())).thenReturn(List.of(memory));

			// 配置缺失（null）：跳过，不触碰任何记忆
			MemoryApplicationService unconfigured = new MemoryApplicationService(
					binderOf(repository, mock(MemoryRecaller.class)), mock(EventStore.class), stubConfig(null));
			assertThat(unconfigured.repairCompactionSummaries()).isZero();

			// 上限足够大：无修复，内容原样
			MemoryApplicationService largeLimit = new MemoryApplicationService(
					binderOf(repository, mock(MemoryRecaller.class)), mock(EventStore.class), stubConfig(10_000));
			assertThat(largeLimit.repairCompactionSummaries()).isZero();
		}

	}

	@Nested
	@DisplayName("单条记忆长度硬限（maxContentLength）")
	class MaxContentLengthTest {

		/** 打桩 configPort 仅携带 maxContentLength */
		private static BusinessConfigPort stubMaxContent(Integer maxChars) {
			BusinessConfigPort port = mock(BusinessConfigPort.class);
			MemorySection memory = new MemorySection(null, null, null, null, null, null, null, null, null, maxChars,
					null);
			when(port.current())
				.thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));
			return port;
		}

		@Test
		void 保存超限内容被拒绝() {
			MemoryApplicationService service = new MemoryApplicationService(
					binderOf(mock(MemoryRepository.class), mock(MemoryRecaller.class)), mock(EventStore.class),
					stubMaxContent(100));

			assertThatThrownBy(() -> service.save(new SaveRequest("x".repeat(101), MemoryType.REFERENCE,
					MemoryScope.GLOBAL, null, null, List.of(), "MANUAL")))
				.isInstanceOf(BusinessException.class)
				.hasMessageContaining("100");
		}

		@Test
		void 更新超限内容被拒绝() {
			MemoryRepository repository = mock(MemoryRepository.class);
			Memory target = activeMemory("正常", 0.5f);
			stubMutate(repository, target);
			MemoryApplicationService service = new MemoryApplicationService(
					binderOf(repository, mock(MemoryRecaller.class)), mock(EventStore.class), stubMaxContent(100));

			assertThatThrownBy(() -> service.update(target.id().value(), "y".repeat(101), null))
				.isInstanceOf(BusinessException.class)
				.hasMessageContaining("100");
		}

		@Test
		void 蒸馏合并产超限被拒绝() {
			MemoryApplicationService service = new MemoryApplicationService(
					binderOf(mock(MemoryRepository.class), mock(MemoryRecaller.class)), mock(EventStore.class),
					stubMaxContent(100));

			assertThatThrownBy(() -> service.mergeMemories("z".repeat(101), MemoryType.REFERENCE, MemoryScope.GLOBAL,
					0.5f, List.of("mem_1", "mem_2"), null))
				.isInstanceOf(BusinessException.class)
				.hasMessageContaining("100");
		}

		@Test
		void 会话类摘要记忆不受单条限制约束() {
			MemoryApplicationService service = new MemoryApplicationService(
					binderOf(mock(MemoryRepository.class), mock(MemoryRecaller.class)), mock(EventStore.class),
					stubMaxContent(100));

			// SESSION_SUMMARY 不进入常驻注入，长度由 compactionSummaryMaxChars 截断语义治理，豁免 100 限制
			assertThatCode(() -> service.save(new SaveRequest("x".repeat(500), MemoryType.SESSION_SUMMARY,
					MemoryScope.SESSION, null, SessionId.of("ses_1"), List.of(), "COMPACTION_HOOK")))
				.doesNotThrowAnyException();
		}

		@Test
		void 未配置上限时不受限() {
			MemoryApplicationService service = new MemoryApplicationService(
					binderOf(mock(MemoryRepository.class), mock(MemoryRecaller.class)), mock(EventStore.class),
					stubMaxContent(null));

			assertThatCode(() -> service.save(new SaveRequest("w".repeat(3000), MemoryType.REFERENCE,
					MemoryScope.GLOBAL, null, null, List.of(), "MANUAL")))
				.doesNotThrowAnyException();
		}

	}

}
