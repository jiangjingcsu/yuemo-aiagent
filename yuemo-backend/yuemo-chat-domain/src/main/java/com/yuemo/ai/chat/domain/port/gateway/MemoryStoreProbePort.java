package com.yuemo.ai.chat.domain.port.gateway;

import java.util.Map;

import com.yuemo.ai.chat.domain.exception.BusinessException;

/**
 * 记忆存储引擎探活端口（写盘前同步验证）。
 * <p>
 * 由 infrastructure 层的 {@code MemoryStoreProbe} 实现，供 {@code BusinessConfigHolder} 在 PATCH
 * memory 段<b>写盘前</b>调用 —— 探活是「先验证后写入」的强同步约束，不能事件化。Holder 经本端口依赖探活器， 避免直接依赖具体实现类（配合
 * {@code ObjectProvider} 按需获取，消除构造器循环依赖）。
 * </p>
 *
 * @see com.yuemo.ai.chat.infrastructure.memory.MemoryStoreProbe
 */
public interface MemoryStoreProbePort {

	/**
	 * 校验并探活 PATCH 中声明的存储引擎；不通过抛 {@link BusinessException}，由调用方中止写盘。
	 * @param patches memory 段 PATCH 字段路径→值（null 值表示删除字段回退 yml 默认）
	 */
	void validateAndProbe(Map<String, Object> patches);

}
