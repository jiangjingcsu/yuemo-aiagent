package com.yuemo.ai.chat.infrastructure.memory.engine;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;

import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

/**
 * 向量引擎模块注册表 -- 按枚举查表分发（替代原 buildStore/probe 的 switch 穷尽性检查）。
 * <p>
 * 启动自检（{@link #verifyCoverage}）：VectorStoreEngine 每个常量必须有对应模块，否则启动即失败 --
 * 把「新增引擎漏注册」从运行期错误提前到启动期。
 * </p>
 */
@Component
public class MemoryStoreEngines {

	private final Map<VectorStoreEngine, MemoryStoreEngineModule> modules;

	public MemoryStoreEngines(List<MemoryStoreEngineModule> moduleList) {
		Map<VectorStoreEngine, MemoryStoreEngineModule> byEngine = new HashMap<>();
		for (MemoryStoreEngineModule module : moduleList) {
			byEngine.put(module.engine(), module);
		}
		this.modules = byEngine;
	}

	/** 启动自检：枚举全覆盖（新增引擎常量而未注册模块时 fail-fast） */
	@PostConstruct
	void verifyCoverage() {
		for (VectorStoreEngine engine : VectorStoreEngine.values()) {
			of(engine);
		}
	}

	/** 按引擎取模块；未注册抛 IllegalStateException（fail-fast） */
	public MemoryStoreEngineModule of(VectorStoreEngine engine) {
		MemoryStoreEngineModule module = modules.get(engine);
		if (module == null) {
			throw new IllegalStateException(
					"向量引擎 " + engine.code() + " 无注册模块（需在 engine 包补充 MemoryStoreEngineModule 实现）");
		}
		return module;
	}

	/** 全部模块（按 VectorStoreEngine.values() 枚举序，保证元数据字段顺序稳定） */
	public List<MemoryStoreEngineModule> all() {
		return Arrays.stream(VectorStoreEngine.values()).map(this::of).toList();
	}

}