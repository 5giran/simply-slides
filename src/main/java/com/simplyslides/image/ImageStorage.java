package com.simplyslides.image;

import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.simplyslides.common.config.StorageProperties;

import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

/**
 * 이미지 파일이 저장소 어디에 어떻게 놓이는지를 아는 곳.
 * 비공개 버킷: uploads/{덱 이미지 ID} (브라우저가 올렸거나 서버가 내려받은 파일, 처리가 끝나면 지운다), originals/{내용 해시} (보관하는 원본)
 * 공개 버킷: {내용 해시}/{가로 크기}.webp
 */
@Component
public class ImageStorage {

	private static final Logger log = LoggerFactory.getLogger(ImageStorage.class);

	public record UploadUrl(URL url, Instant expiresAt) {
	}

	/** 올라온 파일의 내용과, 그 내용을 가리키는 저장소의 ETag. */
	public record Original(byte[] bytes, String eTag) {
	}

	// 파일 이름에 내용 해시가 있어서 내용이 바뀌면 주소도 바뀐다. 그래서 브라우저와 CDN이 1년 동안 다시 묻지 않고 써도 안전하다.
	static final String VARIANT_CACHE_CONTROL = "public, max-age=31536000, immutable";

	private final S3Client s3;

	private final S3Presigner presigner;

	private final String privateBucket;

	private final String publicBucket;

	ImageStorage(S3Client s3, S3Presigner presigner, StorageProperties properties) {
		this.s3 = s3;
		this.presigner = presigner;
		this.privateBucket = properties.privateBucket();
		this.publicBucket = properties.publicBucket();
	}

	/** 브라우저가 올린 파일의 자리. 올릴 때는 내용 해시를 모르므로 덱 이미지 ID로 정한다. */
	static String uploadKey(long deckImageId) {
		return "uploads/" + deckImageId;
	}

	/** 보관하는 원본의 자리. 이름이 내용 해시라서 같은 파일은 한 자리에 한 번만 놓인다. */
	static String originalKey(String contentHash) {
		return "originals/" + contentHash;
	}

	/**
	 * 이 키 하나에 PUT만 할 수 있는 주소를 만든다. 형식과 크기를 서명에 넣는다.
	 * 브라우저가 다른 Content-Type이나 다른 크기로 올리면 저장소가 서명 불일치로 거절한다.
	 */
	public UploadUrl presignUpload(String key, String contentType, long size, Duration ttl) {
		PresignedPutObjectRequest presigned = presigner.presignPutObject(presign -> presign.signatureDuration(ttl)
			.putObjectRequest(put -> put.bucket(privateBucket).key(key).contentType(contentType).contentLength(size)));
		return new UploadUrl(presigned.url(), presigned.expiration());
	}

	/** 올라온 파일의 크기. 파일이 없으면 비어 있다. 본문은 읽지 않는다(HEAD). */
	public OptionalLong uploadedSize(String key) {
		try {
			return OptionalLong.of(s3.headObject(head -> head.bucket(privateBucket).key(key)).contentLength());
		}
		catch (NoSuchKeyException notUploaded) {
			return OptionalLong.empty();
		}
	}

	/**
	 * 서버가 내려받은 파일(Pixabay)을 브라우저가 올린 파일과 같은 자리에 둔다. 그 뒤의 처리는 업로드와 똑같다.
	 */
	public void putUpload(String key, byte[] bytes) {
		s3.putObject(put -> put.bucket(privateBucket).key(key), RequestBody.fromBytes(bytes));
	}

	/** 올라온 파일을 메모리로 읽는다. 크기는 업로드 상한(20MB)을 넘지 않는다(서명에 크기가 들어 있다). */
	public Original download(String key) {
		ResponseBytes<GetObjectResponse> object = s3.getObjectAsBytes(get -> get.bucket(privateBucket).key(key));
		// asByteArrayUnsafe: 응답이 들고 있는 배열을 복사하지 않고 그대로 받는다. 20MB를 두 벌 만들지 않는다.
		return new Original(object.asByteArrayUnsafe(), object.response().eTag());
	}

	/** 크기별 WebP를 공개 버킷에 올린다. Content-Type과 Cache-Control은 파일과 함께 저장되어 내려받을 때 그대로 나간다. */
	public void putVariant(String key, byte[] webp) {
		s3.putObject(put -> put.bucket(publicBucket)
			.key(key)
			.contentType("image/webp")
			.cacheControl(VARIANT_CACHE_CONTROL), RequestBody.fromBytes(webp));
	}

	/**
	 * 올라온 파일을 원본 자리로 복사한다(저장소 안에서 복사하므로 바이트가 서버를 다시 거치지 않는다).
	 * eTag가 같을 때만 복사한다. presigned URL은 만료 전까지 다시 쓸 수 있어서, 해시를 계산한 뒤에 파일이 바뀌었으면 실패시킨다.
	 */
	public void keepOriginal(String uploadKey, String eTag, String originalKey) {
		s3.copyObject(copy -> copy.sourceBucket(privateBucket)
			.sourceKey(uploadKey)
			.copySourceIfMatch(eTag)
			.destinationBucket(privateBucket)
			.destinationKey(originalKey));
	}

	/** 처리가 끝난 임시 파일을 지운다. 실패해도 처리 결과에는 영향이 없다(남은 파일은 저장소의 수명 규칙이 지운다). */
	public void deleteUpload(String key) {
		try {
			s3.deleteObject(delete -> delete.bucket(privateBucket).key(key));
		}
		catch (RuntimeException e) {
			log.warn("임시 파일 {} 삭제 실패", key, e);
		}
	}

	/**
	 * 이미지 파일 하나의 저장소 파일을 모두 지운다: 크기별 WebP(공개 버킷)와 원본(비공개 버킷).
	 * 없는 키를 지워도 저장소는 성공으로 답한다. 하나라도 실패하면 예외가 그대로 나간다(부르는 쪽이 남은 파일을 기록한다).
	 * 한 번에 여러 키를 지우는 요청(DeleteObjects)은 쓰지 않는다. 파일 하나에 많아야 네 개이고, 키 하나를 지우는 요청은 운영 저장소(R2)에서 이미 쓰고 있다.
	 */
	public void deleteFile(ImageFile file) {
		for (int width : file.variantWidths()) {
			s3.deleteObject(delete -> delete.bucket(publicBucket).key(file.variantKey(width)));
		}
		s3.deleteObject(delete -> delete.bucket(privateBucket).key(file.getOriginalKey()));
	}

}
