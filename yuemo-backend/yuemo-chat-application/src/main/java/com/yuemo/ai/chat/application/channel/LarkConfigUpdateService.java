package com.yuemo.ai.chat.application.channel;

import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.stereotype.Service;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkCredentialVerifier;
import com.yuemo.ai.chat.domain.port.channel.LarkCredentialVerifier.Result;

/**
 * 飞书配置原子保存用例（应用层编排）。
 * <p>
 * 衔接「先验证后开启」语义：开启开关或变更凭证时，先在锁内用「补丁后凭证」调用
 * {@link LarkCredentialVerifier#verify(String, String)} 校验；有效才落盘热生效，无效抛
 * {@link BusinessException}(LARK_CREDENTIAL_INVALID)，拒绝落盘（前端据此映射 422 展示）。
 * </p>
 * <p>
 * <b>并发</b>：后端运行在虚拟线程，禁用 {@code synchronized}；这里用 {@link ReentrantLock} 串行化
 * {{@code read-verify-write}} 临界区，避免并发下读到过期快照做校验。
 * </p>
 */
@Service
public class LarkConfigUpdateService {

	/** 锁内执行 read-verify-write 的互斥锁（虚拟线程环境禁用同步块） */
	private final ReentrantLock lock = new ReentrantLock();

	private final LarkConfigStore configStore;

	private final LarkCredentialVerifier credentialVerifier;

	/** 构造器注入应用层依赖（configStore / credentialVerifier） */
	public LarkConfigUpdateService(LarkConfigStore configStore, LarkCredentialVerifier credentialVerifier) {
		this.configStore = configStore;
		this.credentialVerifier = credentialVerifier;
	}

	/**
	 * 原子保存飞书配置：锁内判定是否需要凭证校验，需要则先验证通过后再落盘。
	 * @param patches PATCH 字段（相对 lark 段根），非 null 覆盖
	 * @return 落盘后的新配置快照
	 * @throws BusinessException 凭证无效时（errorCode=LARK_CREDENTIAL_INVALID）
	 */
	public LarkConfig patchAndVerify(Map<String, Object> patches) {
		lock.lock();
		try {
			LarkConfig current = configStore.current();
			if (needVerify(current, patches)) {
				String appId = patchedValue(patches, "appId", current.appId());
				String appSecret = patchedValue(patches, "appSecret", current.appSecret());
				Result result = credentialVerifier.verify(appId, appSecret);
				if (!result.valid()) {
					throw new BusinessException(AppError.LARK_CREDENTIAL_INVALID, result.message());
				}
			}
			return configStore.patchAndSave(patches);
		}
		finally {
			lock.unlock();
		}
	}

	/** 判定是否需要校验：未启用（关开关/未启用态）不校验；启用时凭据变更或从关闭态开启才校验 */
	private boolean needVerify(LarkConfig current, Map<String, Object> patches) {
		boolean enabledNow = patchedEnabled(patches, current.enabled());
		if (!enabledNow) {
			return false;
		}
		boolean credentialChanged = valueChanged(current, patches, "appId")
				|| valueChanged(current, patches, "appSecret");
		return credentialChanged || !current.enabled();
	}

	/** 取「补丁后」enabled：key 不存在回退 current；字符串 "true"/"false" 也能解析，避免外部字符串入参强转异常 */
	private boolean patchedEnabled(Map<String, Object> patches, boolean fallback) {
		if (!patches.containsKey("enabled")) {
			return fallback;
		}
		Object value = patches.get("enabled");
		if (value instanceof Boolean b) {
			return b;
		}
		return Boolean.parseBoolean(String.valueOf(value));
	}

	/** 判定给定凭证字段是否较 current 发生变化（key 存在且新值（null 视为 ""）与 current 字段不等） */
	private boolean valueChanged(LarkConfig current, Map<String, Object> patches, String key) {
		if (!patches.containsKey(key)) {
			return false;
		}
		Object newValue = patches.get(key);
		String newStr = newValue == null ? "" : newValue.toString();
		String currentStr = switch (key) {
			case "appId" -> current.appId();
			default -> current.appSecret();
		};
		return !newStr.equals(currentStr);
	}

	/** 取「补丁后凭证」字段值：key 存在取其值（null 视为 ""），否则回退 current 值 */
	private String patchedValue(Map<String, Object> patches, String key, String currentValue) {
		if (!patches.containsKey(key)) {
			return currentValue;
		}
		Object value = patches.get(key);
		return value == null ? "" : value.toString();
	}

}
