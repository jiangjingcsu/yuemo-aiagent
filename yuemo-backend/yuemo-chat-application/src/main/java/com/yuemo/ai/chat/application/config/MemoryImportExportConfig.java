package com.yuemo.ai.chat.application.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.yuemo.ai.chat.application.service.MemoryBindingService;
import com.yuemo.ai.chat.application.service.MemoryImportExportService;
import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepositoryFactory;

/**
 * 记忆导入/导出应用服务装配 —— 回调绑定仓储供给器。
 * <p>
 * 服务构造采用供给器注入（每次调用时求值，保证导入/导出始终使用最新绑定），此处以方法引用绑定： 向量侧取
 * {@link MemoryBindingService#repository()}（当前绑定，配置变更 rebind 后自动跟随），markdown 文档侧经
 * {@link MemoryRepositoryFactory#create} 取 DOCUMENT 范式实例（工厂内复用同一实例），存储范式取
 * {@link MemoryBindingService#storageMode()}。装配点仅依赖 application 绑定服务与 domain 工厂端口，不触达
 * infra 具体类。
 * </p>
 */
@Configuration
public class MemoryImportExportConfig {

	/**
	 * 装配记忆导入/导出服务。
	 * @param binder 记忆绑定服务（供给当前绑定仓储与当前存储范式）
	 * @param factory 记忆仓储工厂端口（供给 DOCUMENT 文档型仓储）
	 * @return 编排服务 Bean
	 */
	@Bean
	public MemoryImportExportService memoryImportExportService(MemoryBindingService binder,
			MemoryRepositoryFactory factory) {
		return new MemoryImportExportService(binder::repository, () -> factory.create(MemoryStorageMode.DOCUMENT),
				binder::storageMode);
	}

}
