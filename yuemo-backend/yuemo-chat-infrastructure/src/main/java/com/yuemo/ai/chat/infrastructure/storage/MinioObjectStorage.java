package com.yuemo.ai.chat.infrastructure.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;

import com.yuemo.ai.chat.domain.model.shared.OrderedId;
import com.yuemo.ai.chat.domain.model.storage.StorageCategory;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;

import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.errors.MinioException;
import lombok.extern.slf4j.Slf4j;

/**
 * MinIO 对象存储实现（infrastructure 层），实现 {@link ObjectStoragePort}。
 * <p>
 * 合并原 {@code MinioUploadService}（图片上传）+ {@code AudioMinioUploadService}（音频上传）
 * + {@code MinioAudioStorage}（进程内取字节）三个类为单一实现。按 {@link StorageCategory}
 * 区分图片/音频：objectKey 前缀不同（IMAGE=yuemoimg_，AUDIO=yuemoaudio_），bucket 可相同可不同。
 * </p>
 * <p>
 * <b>非 Spring bean</b>：由 {@link ObjectStorageFactory} 按配置手动创建，不走 {@code @Component}
 * 扫描，天然适配 settings.json 运行期热更新配置（每次 reload 重建实例）。
 * </p>
 * <p>
 * 上传走内网 endpoint，{@link #loadBytes} 走 {@code client.getObject}（内网 endpoint，零 HTTP），
 * {@link #resolveRef} 从 publicUrl 截取 objectKey。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["upload(bytes, filename, category)"] --> B["bucket=resolveBucket(category)"]
 *     B --> C["objectKey=prefix+OrderedId+ext"]
 *     C --> D["client.putObject 上传"]
 *     D --> E["publicUrl=publicBaseUrl/bucket/objectKey"]
 *     E --> F["返回 StorageRef(objectKey, publicUrl)"]
 * ```
 * @formatter:on
 */
@Slf4j
public class MinioObjectStorage implements ObjectStoragePort {

	/** 图片 objectKey 前缀（标识图片对象，拼接 {@link OrderedId} 保证唯一有序） */
	private static final String IMAGE_PREFIX = "yuemoimg_";

	/** 音频 objectKey 前缀（标识音频对象，拼接 {@link OrderedId} 保证唯一有序） */
	private static final String AUDIO_PREFIX = "yuemoaudio_";

	/** 默认图片 Content-Type（无法按扩展名推断时兜底） */
	private static final String DEFAULT_IMAGE_CONTENT_TYPE = "image/jpeg";

	/** 默认音频 Content-Type（无法按扩展名推断时兜底） */
	private static final String DEFAULT_AUDIO_CONTENT_TYPE = "audio/wav";

	/** 无扩展名时图片兜底后缀 */
	private static final String DEFAULT_IMAGE_EXT = ".jpg";

	/** 无扩展名时音频兜底后缀 */
	private static final String DEFAULT_AUDIO_EXT = ".wav";

	/** URL 段分隔符（publicUrl 拼接 / 截取规则对称使用） */
	private static final String URL_SEPARATOR = "/";

	private final String endpoint;

	private final String accessKey;

	private final String secretKey;

	private final String imageBucket;

	private final String audioBucket;

	private final String publicBaseUrl;

	/**
	 * 单文件字节上限。
	 * <p>
	 * ponytail: 当前 upload 未做大小的检查（plan 代码未实现），字段先保留待后续加校验。天花板： 上传超大文件会直接打到 MinIO
	 * 才失败，浪费带宽；后续在 upload 入口加 {@code bytes.length > maxBytes} 快速失败即可。
	 * </p>
	 */
	private final long maxBytes;

	public MinioObjectStorage(String endpoint, String accessKey, String secretKey, String imageBucket,
			String audioBucket, String publicBaseUrl, long maxBytes) {
		this.endpoint = endpoint;
		this.accessKey = accessKey;
		this.secretKey = secretKey;
		this.imageBucket = imageBucket;
		this.audioBucket = audioBucket;
		this.publicBaseUrl = publicBaseUrl;
		this.maxBytes = maxBytes;
	}

	@Override
	public StorageRef upload(byte[] bytes, String filename, StorageCategory category) {
		String bucket = resolveBucket(category);
		String prefix = resolvePrefix(category);
		String objectKey = prefix + OrderedId.ascending() + extractExtension(filename, category);
		String contentType = resolveContentType(filename, category);

		MinioClient client = MinioClient.builder().endpoint(endpoint).credentials(accessKey, secretKey).build();
		try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
			client.putObject(PutObjectArgs.builder()
				.bucket(bucket)
				.object(objectKey)
				.stream(in, bytes.length, -1)
				.contentType(contentType)
				.build());
		}
		catch (MinioException | InvalidKeyException | NoSuchAlgorithmException | IOException e) {
			throw new IllegalStateException("MinIO 上传失败: " + e.getMessage(), e);
		}

		String publicUrl = publicBaseUrl + URL_SEPARATOR + bucket + URL_SEPARATOR + objectKey;
		log.info("[MINIO] 上传成功 | category={} | url={} | objectKey={}", category, publicUrl, objectKey);
		return new StorageRef(objectKey, publicUrl);
	}

	@Override
	public byte[] loadBytes(StorageRef ref) {
		// objectKey 前缀决定 bucket：yuemoimg_ → imageBucket，yuemoaudio_ → audioBucket
		String bucket = ref.objectKey().startsWith(IMAGE_PREFIX) ? imageBucket : audioBucket;
		MinioClient client = MinioClient.builder().endpoint(endpoint).credentials(accessKey, secretKey).build();
		try (var stream = client.getObject(GetObjectArgs.builder().bucket(bucket).object(ref.objectKey()).build())) {
			return stream.readAllBytes();
		}
		catch (MinioException | InvalidKeyException | NoSuchAlgorithmException | IOException e) {
			throw new IllegalStateException("进程内取字节失败: objectKey=" + ref.objectKey(), e);
		}
	}

	@Override
	public StorageRef resolveRef(String publicUrl) {
		// 从 publicUrl 截取 objectKey：去掉 publicBaseUrl + "/" + bucket + "/" 前缀
		String imagePrefix = publicBaseUrl + URL_SEPARATOR + imageBucket + URL_SEPARATOR;
		String audioPrefix = publicBaseUrl + URL_SEPARATOR + audioBucket + URL_SEPARATOR;
		String objectKey;
		if (publicUrl.startsWith(imagePrefix)) {
			objectKey = publicUrl.substring(imagePrefix.length());
		}
		else if (publicUrl.startsWith(audioPrefix)) {
			objectKey = publicUrl.substring(audioPrefix.length());
		}
		else {
			// 不匹配已知前缀时原样返回（对齐 MinioAudioStorage.resolveRef 兜底语义）
			objectKey = publicUrl;
		}
		return new StorageRef(objectKey, publicUrl);
	}

	@Override
	public boolean isConfigured() {
		return endpoint != null && !endpoint.isBlank() && accessKey != null && !accessKey.isBlank() && secretKey != null
				&& !secretKey.isBlank() && imageBucket != null && !imageBucket.isBlank();
	}

	private String resolveBucket(StorageCategory category) {
		return category == StorageCategory.IMAGE ? imageBucket : audioBucket;
	}

	private String resolvePrefix(StorageCategory category) {
		return category == StorageCategory.IMAGE ? IMAGE_PREFIX : AUDIO_PREFIX;
	}

	private static String extractExtension(String filename, StorageCategory category) {
		if (filename == null) {
			return category == StorageCategory.IMAGE ? DEFAULT_IMAGE_EXT : DEFAULT_AUDIO_EXT;
		}
		int dot = filename.lastIndexOf('.');
		if (dot < 0 || dot == filename.length() - 1) {
			return category == StorageCategory.IMAGE ? DEFAULT_IMAGE_EXT : DEFAULT_AUDIO_EXT;
		}
		return "." + filename.substring(dot + 1).toLowerCase();
	}

	private static String resolveContentType(String filename, StorageCategory category) {
		if (category == StorageCategory.AUDIO) {
			String ext = filename == null ? "" : filename.toLowerCase();
			if (ext.endsWith(".mp3"))
				return "audio/mpeg";
			if (ext.endsWith(".ogg"))
				return "audio/ogg";
			if (ext.endsWith(".webm"))
				return "audio/webm";
			if (ext.endsWith(".m4a"))
				return "audio/mp4";
			return DEFAULT_AUDIO_CONTENT_TYPE;
		}
		String ext = filename == null ? "" : filename.toLowerCase();
		if (ext.endsWith(".png"))
			return "image/png";
		if (ext.endsWith(".jpg") || ext.endsWith(".jpeg"))
			return "image/jpeg";
		if (ext.endsWith(".gif"))
			return "image/gif";
		if (ext.endsWith(".webp"))
			return "image/webp";
		return DEFAULT_IMAGE_CONTENT_TYPE;
	}

}
