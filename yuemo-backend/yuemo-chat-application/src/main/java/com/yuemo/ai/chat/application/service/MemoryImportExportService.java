package com.yuemo.ai.chat.application.service;

import java.util.List;
import java.util.function.Supplier;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * 记忆导入/导出编排 —— 在向量化存储与文档型 markdown 存储之间相互迁移。
 *
 * <p>
 * 适用范式约束：<b>导入/导出仅面向向量化范式</b>（{@link MemoryStorageMode#DOCUMENT} 之外均视为向量化）。 因为 markdown
 * 文档存储与向量化存储是两个并列范式，只有「向量化」范式下才有「把 markdown 文档导入向量库」、 「把向量记忆导出为 markdown」的迁移语义；文档型范式本身即以
 * markdown 文件为唯一存储，尚无可导入/导出的对端。 在文档型范式下调用的用户操作将被拒绝，映射为约定业务错误
 * {@link AppError#MEMORY_IMPORT_EXPORT_MODE_INVALID}（REST 层经全局异常处理器翻译为 409）。
 * </p>
 *
 * <pre>
 * exportToMarkdown   : vector.listAll() ─► 逐条 markdown.save()  = 向量 ─► markdown
 * importFromMarkdown : markdown.listAll()─► 逐条 vector.save()  = markdown ─► 向量
 * </pre>
 *
 * <p>
 * <b>装配说明（回调绑定）</b>：本类不持有具体仓储引用，而是接收三个供给器 —— 向量侧仓储、markdown 文档仓储与当前存储范式，
 * 由装配点（{@code MemoryImportExportConfig}）以方法引用绑定：向量侧取
 * {@code MemoryBindingService::repository} （当前绑定，配置变更后自动跟随），markdown 侧经
 * {@code MemoryRepositoryFactory.create(DOCUMENT)}，范式取
 * {@code MemoryBindingService::storageMode}。供给器在<b>每次调用时求值</b>，保证导入/导出始终使用最新绑定，
 * 也便于单元测试直接用 lambda 注入任意仓储/范式（不引入 Spring 容器）。
 * </p>
 */
@Slf4j
public class MemoryImportExportService {

	/** 导入/导出结果汇总（imported=导入成功条数，exported=导出条数，skipped=跳过/失败条数） */
	public record ImportExportResult(int imported, int exported, int skipped) {
	}

	/** 向量侧仓储供给器（导出读源 / 导入写目标；当前绑定，调用时求值） */
	private final Supplier<MemoryRepository> vectorProvider;

	/** markdown 文档仓储供给器（导出写目标 / 导入读源） */
	private final Supplier<MemoryRepository> markdownProvider;

	/** 当前存储范式提供者（{@link MemoryStorageMode#DOCUMENT} 表示文档型，其余均为向量化） */
	private final Supplier<MemoryStorageMode> modeSupplier;

	public MemoryImportExportService(Supplier<MemoryRepository> vectorProvider,
			Supplier<MemoryRepository> markdownProvider, Supplier<MemoryStorageMode> modeSupplier) {
		this.vectorProvider = vectorProvider;
		this.markdownProvider = markdownProvider;
		this.modeSupplier = modeSupplier;
	}

	/** 当前是否为向量化范式（DOCUMENT 之外一律视为向量化） */
	public boolean isVectorMode() {
		return modeSupplier.get() != MemoryStorageMode.DOCUMENT;
	}

	/**
	 * 导出：把向量存储中的全部记忆写入 markdown 文档存储。
	 * @return 导出结果（exported=导出条数，imported/skipped 恒 0）
	 */
	public ImportExportResult exportToMarkdown() {
		assertVectorMode();
		MemoryRepository vector = vectorProvider.get();
		MemoryRepository markdown = markdownProvider.get();
		List<Memory> all = vector.listAll();
		for (Memory m : all) {
			markdown.save(m);
		}
		log.info("[MEMORY-EXPORT] 已导出 {} 条记忆到 markdown 文档存储", all.size());
		return new ImportExportResult(0, all.size(), 0);
	}

	/**
	 * 导入：把 markdown 文档存储中的记忆逐条写入向量存储。
	 * <p>
	 * 单条写入失败（如向量化不可用）按降级处理，不阻断整批导入：该条计入 skipped 并告警。
	 * </p>
	 * @return 导入结果（imported=成功条数，exported 恒 0，skipped=写入失败条数）
	 */
	public ImportExportResult importFromMarkdown() {
		assertVectorMode();
		MemoryRepository markdown = markdownProvider.get();
		MemoryRepository vector = vectorProvider.get();
		List<Memory> parsed = markdown.listAll();
		int imported = 0;
		int skipped = 0;
		for (Memory m : parsed) {
			try {
				vector.save(m);
				imported++;
			}
			catch (Exception e) {
				skipped++;
				log.warn("[MEMORY-IMPORT] 单条记忆写入向量存储失败，跳过: id={} ({})", m.id(), e.getMessage());
			}
		}
		log.info("[MEMORY-IMPORT] 导入完成: 成功={}, 跳过={}", imported, skipped);
		return new ImportExportResult(imported, 0, skipped);
	}

	/** 非向量化范式下拒绝导入/导出，抛出约定业务错误 */
	private void assertVectorMode() {
		if (!isVectorMode()) {
			throw new BusinessException(AppError.MEMORY_IMPORT_EXPORT_MODE_INVALID, "当前为文档型存储范式，仅向量化范式支持该操作");
		}
	}

}
