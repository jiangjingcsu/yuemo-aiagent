package com.yuemo.ai.chat.interfaces.controller.memory;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.yuemo.ai.chat.application.service.MemoryDistillCoordinator;
import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveRequest;
import com.yuemo.ai.chat.interfaces.dto.CreateMemoryRequest;
import com.yuemo.ai.chat.interfaces.dto.MemoryResponse;
import com.yuemo.ai.chat.interfaces.dto.MemoryStatsResponse;
import com.yuemo.ai.chat.interfaces.dto.MemoryStatsResponse.DistillInfo;
import com.yuemo.ai.chat.interfaces.dto.MemoryTypeMetaResponse;
import com.yuemo.ai.chat.interfaces.dto.SearchMemoryRequest;
import com.yuemo.ai.chat.interfaces.dto.UpdateMemoryRequest;

import lombok.extern.slf4j.Slf4j;

/**
 * 记忆管理控制器 —— 提供记忆的 CRUD、搜索、统计 REST API。
 * <p>
 * 端点列表：
 * <ul>
 * <li>GET /api/memories — 列表查询（支持 status/type/scope/keyword 过滤）</li>
 * <li>GET /api/memories/{id} — 获取详情</li>
 * <li>POST /api/memories — 创建记忆</li>
 * <li>PUT /api/memories/{id} — 更新记忆</li>
 * <li>DELETE /api/memories/{id} — 软删除</li>
 * <li>POST /api/memories/{id}/restore — 恢复</li>
 * <li>POST /api/memories/{id}/purge — 彻底删除（仅 UI，不可恢复）</li>
 * <li>POST /api/memories/search — 语义搜索</li>
 * <li>GET /api/memories/meta — 类型元数据（短名/描述/重要性/会话类型）</li>
 * <li>GET /api/memories/stats — 统计 + 蒸馏报告</li>
 * </ul>
 */
@Slf4j
@RestController
@RequestMapping("/api/memories")
public class MemoryController {

	private final MemoryOperations memoryOperations;

	private final MemoryDistillCoordinator distillCoordinator;

	public MemoryController(MemoryOperations memoryOperations, MemoryDistillCoordinator distillCoordinator) {
		this.memoryOperations = memoryOperations;
		this.distillCoordinator = distillCoordinator;
	}

	/**
	 * 列表查询。
	 * <p>
	 * 过滤参数：status（逗号分隔）/type（逗号分隔）/scope/workspaceId/keyword。 语义：默认仅返回 ACTIVE；传
	 * allStatuses=true 返回全部状态；传 status 则精确按状态过滤。
	 * </p>
	 */
	@GetMapping
	public List<MemoryResponse> list(@RequestParam(required = false) List<String> status,
			@RequestParam(required = false) List<String> type, @RequestParam(required = false) String scope,
			@RequestParam(required = false) String workspaceId, @RequestParam(required = false) String keyword,
			@RequestParam(defaultValue = "false") boolean allStatuses) {

		List<MemoryType> types = parseTypes(type);
		List<MemoryScope> scopes = parseScopes(scope);
		// HTTP 入站参数为 String，在此解析为值对象；空值表示不过滤（GLOBAL 等无工作区语义）
		WorkspaceId wsId = (workspaceId == null || workspaceId.isBlank()) ? null : WorkspaceId.of(workspaceId);

		// 关键词语义搜索：按 keyword 过滤（类型/状态过滤同样生效），返回携带语义相似度
		if (keyword != null && !keyword.isBlank()) {
			List<MemoryStatus> kwStatuses = parseStatuses(status);
			return memoryOperations.searchByKeywordScored(keyword, wsId, types, kwStatuses, 20, null)
				.stream()
				.map(sm -> MemoryResponse.from(sm.memory(), sm.vectorSimilarity(), sm.combinedScore()))
				.toList();
		}

		// 状态过滤：allStatuses=true 返回全部；显式传 status 精确过滤；默认仅 ACTIVE
		List<MemoryStatus> statuses;
		if (allStatuses) {
			statuses = null;
		}
		else if (status != null && !status.isEmpty()) {
			statuses = parseStatuses(status);
		}
		else {
			statuses = List.of(MemoryStatus.ACTIVE);
		}

		return memoryOperations.listAll(wsId, types, scopes, statuses).stream().map(MemoryResponse::from).toList();
	}

	/** 获取详情 */
	@GetMapping("/{id}")
	public ResponseEntity<MemoryResponse> get(@PathVariable String id) {
		return memoryOperations.findById(id)
			.map(memory -> ResponseEntity.ok(MemoryResponse.from(memory)))
			.orElse(ResponseEntity.notFound().build());
	}

	/** 创建记忆 */
	@PostMapping
	public ResponseEntity<MemoryResponse> create(@RequestBody CreateMemoryRequest request) {
		try {
			MemoryType type = MemoryType.valueOf(request.type());
			MemoryScope scope = MemoryScope.valueOf(request.scope());
			// 入站 DTO 为 String，在此解析为值对象（非法格式抛 IllegalArgumentException → 400）
			WorkspaceId wsId = (request.workspaceId() == null || request.workspaceId().isBlank()) ? null
					: WorkspaceId.of(request.workspaceId());
			SessionId sesId = (request.sessionId() == null || request.sessionId().isBlank()) ? null
					: SessionId.of(request.sessionId());
			SaveRequest saveRequest = new SaveRequest(request.content(), type, scope, wsId, sesId, request.tags(),
					"MANUAL");
			var result = memoryOperations.save(saveRequest);
			return memoryOperations.findById(result.memoryId())
				.map(memory -> ResponseEntity.status(HttpStatus.CREATED).body(MemoryResponse.from(memory)))
				.orElse(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build());
		}
		catch (IllegalArgumentException e) {
			// 无效的 type/scope 或参数校验失败：返回 400，不抛 500
			log.warn("[MEMORY] 创建记忆参数无效: {}", e.getMessage());
			return ResponseEntity.badRequest().build();
		}
	}

	/** 更新记忆（内容 + 重要性） */
	@PutMapping("/{id}")
	public ResponseEntity<MemoryResponse> update(@PathVariable String id, @RequestBody UpdateMemoryRequest request) {
		return memoryOperations.update(id, request.content(), request.importance())
			.map(memory -> ResponseEntity.ok(MemoryResponse.from(memory)))
			.orElse(ResponseEntity.notFound().build());
	}

	/** 软删除 */
	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void softDelete(@PathVariable String id) {
		memoryOperations.softDelete(id);
	}

	/** 恢复 */
	@PostMapping("/{id}/restore")
	public ResponseEntity<MemoryResponse> restore(@PathVariable String id) {
		memoryOperations.restore(id);
		return memoryOperations.findById(id)
			.map(memory -> ResponseEntity.ok(MemoryResponse.from(memory)))
			.orElse(ResponseEntity.notFound().build());
	}

	/** 彻底删除（物理删除，不可恢复） */
	@PostMapping("/{id}/purge")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void purge(@PathVariable String id) {
		memoryOperations.purge(id);
	}

	/** 语义搜索 */
	@PostMapping("/search")
	public List<MemoryResponse> search(@RequestBody SearchMemoryRequest request) {
		List<MemoryType> types = parseTypes(request.types());
		List<MemoryStatus> statuses = parseStatuses(request.statuses());
		int topK = request.topK() != null ? Math.min(request.topK(), 20) : 10;
		// 入站 DTO 为 String，在此解析为值对象（空值表示不过滤）
		String ws = request.workspaceId();
		WorkspaceId wsId = (ws == null || ws.isBlank()) ? null : WorkspaceId.of(ws);
		log.info("[MEMORY] 语义搜索请求: query={}, workspaceId={}, types={}, statuses={}, topK={}, threshold={}",
				request.query(), request.workspaceId(), types, statuses, topK, request.similarityThreshold());
		List<com.yuemo.ai.chat.domain.model.memory.ScoredMemory> results = memoryOperations
			.searchByKeywordScored(request.query(), wsId, types, statuses, topK, request.similarityThreshold());
		log.info("[MEMORY] 语义搜索响应: query={}, 命中条数={}", request.query(), results.size());
		return results.stream()
			.map(sm -> MemoryResponse.from(sm.memory(), sm.vectorSimilarity(), sm.combinedScore()))
			.toList();
	}

	/**
	 * 类型元数据 —— 下发全部记忆类型的「短名 + 中文描述 + 默认重要性 + 是否会话历史类」，作为类型文案的唯一权威来源。
	 * <p>
	 * 前端启动时拉取并构建展示映射，避免与前端硬编码标签重复维护。
	 * </p>
	 */
	@GetMapping("/meta")
	public List<MemoryTypeMetaResponse> meta() {
		return Arrays.stream(MemoryType.values()).map(MemoryTypeMetaResponse::from).toList();
	}

	/** 统计 + 蒸馏报告 */
	@GetMapping("/stats")
	public MemoryStatsResponse stats() {
		var byStatus = memoryOperations.countByAllStatuses();
		MemoryDistillCoordinator.DistillStatus status = distillCoordinator.getStatus();
		DistillInfo distill = new DistillInfo(status.activeCount(), status.totalCount(), status.daysSinceLastDistill(),
				status.thresholdReached() || status.intervalReached());
		return MemoryStatsResponse.from(byStatus, distill);
	}

	/**
	 * 存量压缩摘要记忆修复（一次性维护）：扫描全库 SESSION_SUMMARY 记忆，超过当前生效
	 * {@code memory.compaction-summary-max-chars} 的内容就地截断（保留 compactionId 指针）。
	 * 对齐新入库时的长度治理，用于清理历史版本留下的超长摘要记忆。
	 * @return 实际修复的记忆条数
	 */
	@PostMapping("/repair-compaction-summaries")
	public int repairCompactionSummaries() {
		return memoryOperations.repairCompactionSummaries();
	}

	// ============ 工具方法 ============

	private List<MemoryType> parseTypes(List<String> typeNames) {
		if (typeNames == null || typeNames.isEmpty()) {
			return null;
		}
		return typeNames.stream()
			.map(String::trim)
			.filter(s -> !s.isEmpty())
			.map(MemoryType::valueOf)
			.collect(Collectors.toList());
	}

	private List<MemoryStatus> parseStatuses(List<String> statusNames) {
		if (statusNames == null || statusNames.isEmpty()) {
			return null;
		}
		return statusNames.stream()
			.map(String::trim)
			.filter(s -> !s.isEmpty())
			.map(MemoryStatus::valueOf)
			.collect(Collectors.toList());
	}

	private List<MemoryScope> parseScopes(String scopeName) {
		if (scopeName == null || scopeName.isBlank()) {
			return null;
		}
		return List.of(MemoryScope.valueOf(scopeName.trim()));
	}

}