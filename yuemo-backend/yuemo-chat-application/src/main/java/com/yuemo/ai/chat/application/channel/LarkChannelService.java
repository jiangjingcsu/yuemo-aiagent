package com.yuemo.ai.chat.application.channel;

import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.application.service.PermissionApplicationService;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import lombok.extern.slf4j.Slf4j;
import reactor.core.Disposable;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * 飞书通道编排服务（应用层用例，只负责业务编排与生命周期）。
 * <p>
 * 串联飞书接入的两段流程，Agent 内核（admitPrompt / 事件流）零改动：
 * </p>
 * <ol>
 * <li><b>Inbound</b>：transport 回调入站消息 -> 白名单校验 -> {@code /yuemo} 通用命令或 prompt -> 目录解析 ->
 * 确保 workspace + session -> 调
 * {@link SessionApplicationService#admitPrompt}（{@link LarkInboundHandler}）。</li>
 * <li><b>Outbound（全局镜像）</b>：订阅<b>全局事件流</b>（{@link SessionApplicationService#subscribeGlobal}），
 * 对每个事件按其 workspace 归属目录<b>反向查询</b>会话绑定，命中则把流式文本按节流间隔 patch 飞书卡片，形成"打字机"回复
 * （{@link LarkTurnMirror}）。</li>
 * </ol>
 * <p>
 * <b>职责拆分（本类只做生命周期与装配）</b>：
 * </p>
 * <ul>
 * <li>{@link LarkInboundHandler}：入站消息与 {@code /yuemo} 通用命令、绑定引导。</li>
 * <li>{@link LarkCardActionHandler}：卡片交互回调（绑定/切换工作区/切换会话/权限/查看文件）。</li>
 * <li>{@link LarkTurnMirror}：全局事件流镜像与回复聚合状态。</li>
 * <li>{@link LarkSwitchCardSender}：切换工作区/会话卡片渲染（命令与切换回调共用）。</li>
 * </ul>
 * <p>
 * <b>DDD 分层</b>：本类只做编排（生命周期 / 装配 / 订阅桥接），不承载领域逻辑。领域对象与规则下沉到 domain 层
 * {@code com.yuemo.ai.chat.domain.model.channel.lark}：回复累加器（{@code LarkReplyAggregator}）、白名单
 * （{@code LarkWhitelistPolicy}）、/yuemo 通用命令协议（{@code LarkSwitchCommand}）、目录解析
 * （{@code LarkDirectoryResolver}）。transport / bindingStore 均为 domain 端口（实现见
 * {@code LarkTransportConfiguration}），本类不感知飞书 SDK。装配（开关 / 生命周期启停）由 starter 组合根
 * {@code LarkChannelConfig} 通过 {@code @Bean(initMethod="start", destroyMethod="stop")}
 * 完成，仅在 {@code lark.enabled=true} 时装配。
 * </p>
 */
@Slf4j
public class LarkChannelService {

	private final LarkTransport transport;

	private final LarkConfigStore configStore;

	private final SessionApplicationService sessionService;

	/** 入站消息处理器（transport 消息回调）。 */
	private final LarkInboundHandler inboundHandler;

	/** 卡片交互回调处理器（transport 卡片回调）。 */
	private final LarkCardActionHandler cardActionHandler;

	/** 全局事件流镜像（回复聚合状态）。 */
	private final LarkTurnMirror mirror;

	/** 传输是否已启动（LarkConfig.enabled 运行时切换的依据）。 */
	private volatile boolean running = false;

	/**
	 * 生命周期互斥锁（start/stop/reconfigure 串行化，防启停与配置切换并发竞态）。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本服务运行在虚拟线程池上，{@code synchronized}
	 * 持锁阻塞时 会 <b>pin</b> 虚拟线程到载体线程，浪费平台线程；{@link ReentrantLock} 不触发 pinning。
	 * </p>
	 */
	private final ReentrantLock lifecycleLock = new ReentrantLock();

	/** 全局事件流订阅（start 时建立，stop / 关开关时释放）。 */
	private Disposable globalSubscription;

	/**
	 * 飞书事件隔离调度器（单线程，{@code start} 时创建、{@code stop} 时释放）。
	 * <p>
	 * {@link LarkTurnMirror#handleEnvelope} 内做同步
	 * HTTP（{@code transport.patchText/sendText}），必须用独立单线程 Scheduler + {@code publishOn} 从
	 * EventBus 单发射线程上隔离，否则会把桌面端 SSE 推送一并拖慢。
	 * </p>
	 * <p>
	 * 约定（后续第三方镜像通道请复用此模式，勿在 EventBus 加全局发散）：任何在订阅回调内做阻塞 IO 的通道， 必须<b>双重背压隔离</b>——① 订阅链先接
	 * {@code onBackpressureBuffer}（无界缓冲，对 multicast sink 始终持有 无界请求，飞书侧积压不传导回全局 sink）；②
	 * 再各自持有一个独立<b>单线程</b> Scheduler + publishOn（单线程保证 per-session 事件顺序、节流/累加器不并发，且把慢 HTTP
	 * 挪出 sink 的 drain 线程）。
	 * </p>
	 */
	private Scheduler feishuScheduler;

	/**
	 * @param transport 飞书传输端口（inbound/outbound）
	 * @param bindingStore 会话/项目映射存储端口
	 * @param configStore 飞书配置存储端口（enabled/白名单/节流/私聊目录，运行期动态读取）
	 * @param workspaceService 工作区应用服务（按目录复现/创建工作区）
	 * @param sessionService 会话应用服务（创建会话 + admitPrompt + 全局事件流）
	 * @param permissionService 权限询问应用服务（权限按钮回调唤醒阻塞线程）
	 */
	public LarkChannelService(LarkTransport transport, LarkBindingStore bindingStore, LarkConfigStore configStore,
			WorkspaceApplicationService workspaceService, SessionApplicationService sessionService,
			PermissionApplicationService permissionService) {
		this.transport = transport;
		this.configStore = configStore;
		this.sessionService = sessionService;
		this.mirror = new LarkTurnMirror(transport, bindingStore, configStore, workspaceService);
		LarkSwitchCardSender switchCardSender = new LarkSwitchCardSender(transport, bindingStore, workspaceService,
				sessionService);
		this.inboundHandler = new LarkInboundHandler(transport, bindingStore, configStore, workspaceService,
				sessionService, switchCardSender);
		this.cardActionHandler = new LarkCardActionHandler(transport, bindingStore, configStore, workspaceService,
				sessionService, permissionService, switchCardSender, mirror);
	}

	/**
	 * 测试缝构造：显式注入飞书事件调度器（如 {@code Schedulers.immediate()} 使镜像订阅同步执行，便于单测逐事件断言）。
	 * <p>
	 * 生产路径默认在 {@link #start} 内创建独立单线程调度器（{@code Schedulers.newSingle}）；此处仅用于让测试可注入
	 * 确定性调度器，避免 publishOn 的异步时序导致断言竞态。业务语义不变。
	 * </p>
	 * @param feishuScheduler 飞书事件隔离调度器（非 null 时 {@link #start} 不再自行创建）
	 */
	LarkChannelService(LarkTransport transport, LarkBindingStore bindingStore, LarkConfigStore configStore,
			WorkspaceApplicationService workspaceService, SessionApplicationService sessionService,
			PermissionApplicationService permissionService, Scheduler feishuScheduler) {
		this(transport, bindingStore, configStore, workspaceService, sessionService, permissionService);
		this.feishuScheduler = feishuScheduler;
	}

	/**
	 * 启动飞书接入：注册入站回调并交给 transport 建立连接，同时建立全局事件流镜像订阅（由组合根 {@code initMethod="start"} 驱动）。
	 * <p>
	 * {@code LarkConfig.enabled=false} 时不建立连接（幂等跳过）；enabled 为 true 且已启动时也跳过。
	 * </p>
	 */
	public void start() {
		lifecycleLock.lock();
		try {
			if (running) {
				return;
			}
			LarkConfig config = configStore.current();
			if (!config.enabled()) {
				log.info("[LarkChannel] 飞书通道未启用（lark.enabled=false），跳过连接");
				return;
			}
			transport.start(inboundHandler::onInboundMessage);
			// 卡片交互回调（引导卡片按钮点选完成项目绑定）
			transport.setOnCardAction(cardActionHandler::onCardAction);
			// 全局镜像订阅：无论飞书还是前端发起的会话，只要其项目目录绑定过飞书会话，回复都镜像推送
			// 隔离关键：mirror.handleEnvelope 内做同步 HTTP（patchText/sendText），必须 publishOn
			// 到独立单线程
			// Scheduler，避免阻塞 EventBus 单发射线程、拖慢桌面端 SSE 推送（约定见 feishuScheduler 字段注释）。
			if (this.feishuScheduler == null) {
				this.feishuScheduler = Schedulers.newSingle("feishu-event", true);
			}
			globalSubscription = sessionService.subscribeGlobal()
				// 背压隔离关键（双重）：globalSink 是 multicast，Reactor 按「最慢订阅者」分发
				// （conforming to lowest demand）。仅 publishOn 隔离执行线程不够——飞书同步 HTTP 慢时
				// publishOn 队列积压、对上游 request 降为 0，multicast sink 会因此暂停向所有订阅者分发，
				// 把桌面端 SSE 一并拖慢。onBackpressureBuffer(MAX) 使本订阅对上游始终持有无界请求，
				// 飞书侧积压只发生在自身缓冲，不再传导回 globalSink（约定见 feishuScheduler 字段注释）。
				.onBackpressureBuffer(Integer.MAX_VALUE)
				.publishOn(feishuScheduler)
				.subscribe(mirror::handleEnvelope);
			this.running = true;
			log.info("[LarkChannel] 飞书通道已启动 | allowedUsers={} | allowedChats={}", config.allowedUserIds(),
					config.allowedChatIds());
		}
		finally {
			lifecycleLock.unlock();
		}
	}

	/**
	 * 停止飞书接入，并释放全局事件流订阅与镜像状态（由组合根 {@code destroyMethod="stop"} 驱动）。
	 */
	public void stop() {
		lifecycleLock.lock();
		try {
			if (!running) {
				return;
			}
			if (globalSubscription != null) {
				globalSubscription.dispose();
				globalSubscription = null;
			}
			if (feishuScheduler != null) {
				feishuScheduler.dispose();
				feishuScheduler = null;
			}
			mirror.stop();
			transport.stop();
			this.running = false;
		}
		finally {
			lifecycleLock.unlock();
		}
	}

	/**
	 * 配置变更后重新评估连接状态（由 {@code LarkConfigChangedEvent} listener 触发）。
	 * <p>
	 * enabled 从关到开时启动传输、从开到关时停止；白名单/节流/私聊目录等字段在后续处理中动态读取
	 * {@link LarkConfigStore#current()} 生效，无需重建通道。
	 * </p>
	 */
	public void reconfigure() {
		// 持锁后调用 start/stop 嵌套加锁：ReentrantLock 可重入，无需担心死锁
		lifecycleLock.lock();
		try {
			boolean shouldRun = configStore.current().enabled();
			if (shouldRun && !running) {
				start();
			}
			else if (!shouldRun && running) {
				stop();
			}
		}
		finally {
			lifecycleLock.unlock();
		}
	}

}
