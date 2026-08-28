package com.yuemo.ai.chat.domain.port.channel;

/**
 * 飞书应用凭证校验端口（domain 层抽象）。
 * <p>
 * 用于「先验证后开启」语义：用户在设置页配置 {@code appId}/{@code appSecret} 后，前端调用验证接口确认凭证
 * 有效，有效才允许开启飞书接入，避免「配置错误却开启了接入」造成的困惑。本端口是该能力的 domain 契约， 由 infrastructure 层调用飞书 OpenAPI
 * 换取 {@code tenant_access_token} 实现。
 * </p>
 * <p>
 * 仅负责「拿到一对凭证，判断是否有效」，不读写运行期配置、不建立连接。校验成败的语义交由调用方基于 {@link Result} 的 {@code valid}
 * 字段决定，本端口不抛异常表达「凭证无效」（仅网络异常等非预期错误抛）。
 * </p>
 */
public interface LarkCredentialVerifier {

	/**
	 * 校验一对飞书应用凭证是否有效（用 appId/appSecret 换取 tenant_access_token，换取成功即有效）。
	 * @param appId 飞书自建应用 App ID（形如 cli_xxx）
	 * @param appSecret 飞书自建应用 App Secret
	 * @return 校验结果 {@link Result}；凭证无效时 {@code valid=false} 且带具体原因
	 */
	Result verify(String appId, String appSecret);

	/**
	 * 凭证校验结果（domain 值对象，不可变）。
	 *
	 * @param valid 是否有效
	 * @param message 面向用户的说明（有效时简述成功，无效时给出失败原因）
	 */
	record Result(boolean valid, String message) {

		/** 校验成功结果（不含具体 token，仅 true + 提示） */
		public static Result ok() {
			return new Result(true, "应用凭证有效");
		}

		/** 校验失败结果（携带失败原因） */
		public static Result fail(String message) {
			return new Result(false, message);
		}
	}

}