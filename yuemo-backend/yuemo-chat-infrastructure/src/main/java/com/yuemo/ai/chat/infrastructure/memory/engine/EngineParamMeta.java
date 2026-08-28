package com.yuemo.ai.chat.infrastructure.memory.engine;

/**
 * 引擎连接参数元数据（驱动 ChatSettingsMetadataProvider 字段注册与前端渲染）。
 *
 * @param key 参数键（全小写单词，构成 PATCH 扁平路径 vectorStore.engineParams.&lt;engine&gt;.&lt;key&gt;）
 * @param label 中文标签（表单字段名）
 * @param defaultValue yml 未提供时的兜底默认值（字符串）
 * @param desc 描述说明
 */
public record EngineParamMeta(String key, String label, String defaultValue, String desc) {
}