package com.yuemo.ai.chat.infrastructure.sandbox.exception;

/** Docker 连接失败异常（DOCKER_HOST 不可达、daemon 未启动、transport 不支持等）。 */
public class SandboxConnectionException extends RuntimeException {

	public SandboxConnectionException(String message) {
		super(message);
	}

	public SandboxConnectionException(String message, Throwable cause) {
		super(message, cause);
	}

}