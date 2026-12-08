package com.simplyslides.image;

import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;

import org.springframework.stereotype.Component;

import com.simplyslides.common.config.StorageProperties;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

/**
 * 이미지 파일이 저장소 어디에 어떻게 놓이는지를 아는 곳.
 * 비공개 버킷: uploads/{덱 이미지 ID} (브라우저가 올린 파일, 처리가 끝나면 지운다), originals/{내용 해시} (보관하는 원본)
 * 공개 버킷: {내용 해시}/{가로 크기}.webp
 */
@Component
public class ImageStorage {

	public record UploadUrl(URL url, Instant expiresAt) {
	}

	private final S3Client s3;

	private final S3Presigner presigner;

	private final String privateBucket;

	ImageStorage(S3Client s3, S3Presigner presigner, StorageProperties properties) {
		this.s3 = s3;
		this.presigner = presigner;
		this.privateBucket = properties.privateBucket();
	}

	/** 브라우저가 올린 파일의 자리. 올릴 때는 내용 해시를 모르므로 덱 이미지 ID로 정한다. */
	static String uploadKey(long deckImageId) {
		return "uploads/" + deckImageId;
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

}
