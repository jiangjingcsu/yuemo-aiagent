package com.yuemo.ai.chat.domain.model.chatcontext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link MediaRef} 媒体引用值对象单元测试。
 * <p>
 * 对齐「MediaRef 只存 mediaId + mimeType 引用，不再内嵌 base64 字节」契约： 两种形态（url 形态 / mediaId 形态）与
 * url+mediaId 均为空的快速失败校验。
 * </p>
 */
@DisplayName("MediaRef 媒体引用值对象")
class MediaRefTest {

	@Test
	void imageBase64存本地媒体引用() {
		MediaRef ref = MediaRef.imageBase64("media_x", "image/png");
		assertThat(ref.mediaId()).isEqualTo("media_x");
		assertThat(ref.mimeType()).isEqualTo("image/png");
		assertThat(ref.url()).isNull();
		assertThat(ref.isBase64()).isTrue();
	}

	@Test
	void imageRef存URL引用() {
		MediaRef ref = MediaRef.imageRef("http://example.com/a.png");
		assertThat(ref.url()).isEqualTo("http://example.com/a.png");
		assertThat(ref.mediaId()).isNull();
		assertThat(ref.isBase64()).isFalse();
	}

	@Test
	void url与mediaId均为空抛出异常() {
		assertThatThrownBy(() -> new MediaRef(MediaRef.TYPE_IMAGE_BASE64, null, null, null))
			.isInstanceOf(IllegalArgumentException.class);
	}

}
