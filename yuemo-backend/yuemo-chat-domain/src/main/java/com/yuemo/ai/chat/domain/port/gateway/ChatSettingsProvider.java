package com.yuemo.ai.chat.domain.port.gateway;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.FieldMeta;
import com.yuemo.ai.chat.domain.port.registry.Reloadable;

/**
 * ChatSettings 提供者端口。
 * <p>
 * 将 {@link ChatSettings} 的读写能力抽象为 domain 端口，供 application 层的
 * {@code AdminApplicationService} 与 infrastructure 层的 {@code BusinessConfigHolder} 调用，
 * 避免上层直接依赖 infrastructure 的 {@code ChatSettingsLoader}。由 infrastructure 层的
 * {@code ChatSettingsLoader} 实现。
 * </p>
 * <p>
 * <b>覆盖项语义</b>：本端口返回的 {@link ChatSettings} 是 settings.json 中的<b>原始覆盖项</b>（不含 yml
 * 默认值）。{@link BusinessConfigHolder} 负责将 yml 默认值与本端口返回的覆盖项合并得到最终生效快照
 * {@code BusinessConfigSnapshot}，业务消费者注入 {@code ToolConfigPort}（由 Holder 实现）读取生效值。
 * </p>
 * <p>
 * 对齐 {@link RuleFileProvider}/{@link YuemoMdProvider} 的设计：domain 端口 + infrastructure 实现 +
 * application 委派。继承 {@link Reloadable} 与其它 Registry/Provider 语义一致：调用 {@link #reload()}
 * 重新读盘后下次 {@link #load()} 拿到最新配置。
 * </p>
 * <p>
 * ponytail: {@code reload()} 由 {@code ChatModelRegistry} 负责调用（重建 ChatModel）， 本端口仅暴露
 * load/save/patchAndSave 三个读原子的设置 IO 操作，避免与 {@code ChatModelRegistry.reload()} 职责重叠。
 * </p>
 */
public interface ChatSettingsProvider extends Reloadable {

	/**
	 * 加载当前 ChatSettings（最新一次磁盘读取的覆盖项快照，<b>不含 yml 默认值</b>）。
	 * <p>
	 * 返回的 {@link ChatSettings} 为不可变 record，调用方可安全缓存。文件不存在或为空时返回
	 * {@link ChatSettings#empty()}，不抛异常。{@link BusinessConfigHolder} 调用本方法读取覆盖项后自行合并 yml
	 * 默认值。
	 * </p>
	 * @return 当前 ChatSettings 覆盖项快照
	 */
	ChatSettings load();

	/**
	 * 整体覆盖式保存 ChatSettings 到用户级配置文件。
	 * <p>
	 * 用于设置页"初始化/编辑模型配置"功能：前端表单整体提交，后端覆盖式写入文件。 调用方负责后续触发
	 * {@code AdminApplicationService.reloadModels()} 让新配置生效（重建 ChatModel + ChatClient）。
	 * </p>
	 * @param settings 待保存的 ChatSettings
	 */
	void save(ChatSettings settings);

	/**
	 * PATCH 业务配置段并保存（覆盖项语义）。
	 * <p>
	 * <b>语义</b>：
	 * </p>
	 * <ul>
	 * <li><b>null 值</b>表示<b>删除</b>该字段（用户回退到 yml 默认值时提交 null）</li>
	 * <li><b>非 null 值</b>表示<b>覆盖</b>该字段</li>
	 * <li><b>空对象节点</b>（如 {@code {}}）会被清理掉（防止配置文件残留无意义空节点）</li>
	 * </ul>
	 * <p>
	 * 校验：按 {@code FieldMeta} 元数据对非 null 的业务字段做硬限制校验（min/max/enum）， 校验失败抛
	 * {@link IllegalArgumentException}。
	 * </p>
	 * <p>
	 * 返回值：写盘后重新读盘反序列化的 {@link ChatSettings}（覆盖项快照，<b>不含 yml 默认值</b>）。
	 * {@link BusinessConfigHolder} 调用本方法后会自行合并 yml 默认 + 新覆盖项得到生效快照。
	 * </p>
	 * @param patches 字段路径→值（如 {@code "chat.ask.timeoutSeconds"→120}），null 值表示删除字段
	 * @return 写盘后的覆盖项快照
	 * @throws IllegalArgumentException 校验失败（越界/非法枚举），由全局异常处理器翻译为 400
	 */
	ChatSettings patchAndSave(Map<String, Object> patches);

	/**
	 * PATCH 指定功能段并保存（覆盖项语义）。
	 * <p>
	 * 与 {@link #patchAndSave(Map)} 区别：本方法接收<b>相对段根</b>的字段路径（如
	 * {@code "ask.timeoutSeconds"} 而非 {@code "chat.ask.timeoutSeconds"}），由实现按
	 * {@link ConfigSegment#settingsPrefix()} 拼接完整路径后复用 现有合并逻辑。校验也仅针对该段的 FieldMeta（按 group
	 * 过滤），避免无关段被误校验。
	 * </p>
	 * @param segment 配置功能段
	 * @param patches 字段路径→值（相对段根），null 值表示删除字段
	 * @return 写盘后的覆盖项快照
	 */
	ChatSettings patchSegmentAndSave(ConfigSegment segment, Map<String, Object> patches);

	/**
	 * 列出所有业务配置字段的元数据（渲染与校验规则）。
	 * <p>
	 * 设置页 GET 接口返回给前端，前端据此渲染表单控件（NInputNumber/NSelect/NSwitch）并做前端校验； 后端 PATCH
	 * 时按本元数据做硬限制校验。{@code defaultValue} 字段由 {@link BusinessConfigHolder#ymlDefaults()}
	 * 提供， 保证前端展示的默认值与后端实际生效值一致。
	 * </p>
	 * @return 字段元数据列表（顺序稳定）
	 */
	List<FieldMeta> listFieldMetadata();

}
