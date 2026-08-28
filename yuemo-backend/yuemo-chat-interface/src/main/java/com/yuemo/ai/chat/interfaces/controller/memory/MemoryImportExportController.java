package com.yuemo.ai.chat.interfaces.controller.memory;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.yuemo.ai.chat.application.service.MemoryImportExportService;
import com.yuemo.ai.chat.application.service.MemoryImportExportService.ImportExportResult;

import lombok.extern.slf4j.Slf4j;

/**
 * 记忆导入/导出控制器 —— 提供向量化范式下与 markdown 文档存储互转的 REST API。
 * <p>
 * 端点列表（均在向量化存储范式下可用，文档型范式返回约定业务错误）：
 * <ul>
 * <li>POST /api/memory/import-from-markdown — 从 markdown 文档存储导入记忆到向量库</li>
 * <li>POST /api/memory/export-to-markdown — 把向量库记忆导出为 markdown 文档</li>
 * </ul>
 * </p>
 */
@Slf4j
@RestController
@RequestMapping("/api/memory")
public class MemoryImportExportController {

	private final MemoryImportExportService importExportService;

	public MemoryImportExportController(MemoryImportExportService importExportService) {
		this.importExportService = importExportService;
	}

	/** 从 markdown 文档存储导入记忆到向量库 */
	@PostMapping("/import-from-markdown")
	public ImportExportResult importFromMarkdown() {
		ImportExportResult result = importExportService.importFromMarkdown();
		log.info("[MEMORY-IMPORT] 导入完成: imported={}, skipped={}", result.imported(), result.skipped());
		return result;
	}

	/** 把向量库记忆导出为 markdown 文档 */
	@PostMapping("/export-to-markdown")
	public ImportExportResult exportToMarkdown() {
		ImportExportResult result = importExportService.exportToMarkdown();
		log.info("[MEMORY-EXPORT] 导出完成: exported={}", result.exported());
		return result;
	}

}