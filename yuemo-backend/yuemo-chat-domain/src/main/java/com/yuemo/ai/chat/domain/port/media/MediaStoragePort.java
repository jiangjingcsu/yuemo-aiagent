package com.yuemo.ai.chat.domain.port.media;

import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 媒体存储端口：本地媒体文件与引用之间的转换契约。
 * <p>
 * 实现方在 infra 层（LocalMediaStorage），按会话目录存储媒体字节，jsonl 只存引用。
 * </p>
 */
public interface MediaStoragePort {

	/** 把 data URL（data:&lt;mime&gt;;base64,&lt;payload&gt;）持久化为会话媒体目录文件，返回 mediaId 引用 */
	MediaRef persistBase64(String base64Data, SessionId sessionId);

	/** 按引用读取媒体字节（文件缺失抛异常，信任边界快速失败） */
	byte[] loadBytes(MediaRef ref, SessionId sessionId);

	/** 删除指定会话的媒体目录 */
	void deleteBySession(SessionId sessionId);

}
