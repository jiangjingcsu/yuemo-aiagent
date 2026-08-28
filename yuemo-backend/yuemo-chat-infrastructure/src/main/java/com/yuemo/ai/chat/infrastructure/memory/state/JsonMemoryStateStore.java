package com.yuemo.ai.chat.infrastructure.memory.state;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.VectorStoreSection;
import com.yuemo.ai.chat.domain.port.memory.MemoryStateStore;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 记忆运行状态 JSON 文件存储 —— 状态文件与向量库同目录（{@code <store-path>/lifecycle-state.json}）。
 * <p>
 * 写入策略：先写 {@code .tmp} 临时文件再原子 rename 覆盖（对齐 {@link AtomicVectorStoreWriter} 的写法， 但不做备份滚动
 * —— 状态文件损坏的代价仅是任务重跑一次，任务本身幂等）。读取时文件不存在或损坏均降级为 空状态并 warn 日志，不抛错阻断调度流程。
 * </p>
 */
@Slf4j
@Component
public class JsonMemoryStateStore implements MemoryStateStore {

	private static final String STATE_FILE_NAME = "lifecycle-state.json";

	private final BusinessConfigHolder configHolder;

	private final ObjectMapper objectMapper;

	public JsonMemoryStateStore(BusinessConfigHolder configHolder, ObjectMapper objectMapper) {
		this.configHolder = configHolder;
		this.objectMapper = objectMapper;
	}

	@Override
	public State load() {
		Path file = stateFile();
		if (!Files.exists(file)) {
			return State.empty();
		}
		try {
			State state = objectMapper.readValue(Files.readString(file), State.class);
			return state != null ? state : State.empty();
		}
		catch (Exception e) {
			log.warn("[MEMORY] 状态文件损坏，按空状态处理（任务将重跑一次，幂等无害）: {}", e.getMessage());
			return State.empty();
		}
	}

	@Override
	public void save(State state) {
		try {
			Path target = stateFile();
			Files.createDirectories(target.getParent());
			Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
			Files.writeString(tmp, objectMapper.writeValueAsString(state));
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (Exception e) {
			// 状态写入失败不阻断任务流程：下次检查会重跑任务（幂等），仅记录错误
			log.error("[MEMORY] 状态文件写入失败: {}", e.getMessage(), e);
		}
	}

	private Path stateFile() {
		var memory = configHolder.current() != null ? configHolder.current().memory() : null;
		VectorStoreSection vectorStore = memory != null ? memory.vectorStore() : null;
		// 缺省回退领域默认目录，对齐 MemoryStoreRegistry.storeFile，防 document 模式下 vectorStore 为空导致 NPE
		String storePath = vectorStore == null ? VectorStoreSection.defaultStorePath()
				: vectorStore.storePathOrDefault();
		return Path.of(storePath).resolve(STATE_FILE_NAME);
	}

}
