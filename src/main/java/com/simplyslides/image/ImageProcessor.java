package com.simplyslides.image;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.simplyslides.image.ImageConverter.Converted;
import com.simplyslides.image.ImageStorage.Original;

/**
 * 덱 이미지 한 건을 처리한다: 올린 파일 내려받기 → 내용 해시 → 크기별 WebP 변환 → 저장 → READY.
 * 트랜잭션으로 묶지 않는다. 내려받기·디코딩·올리기가 도는 몇 초 동안 DB 커넥션을 잡고 있지 않으려고,
 * DB에는 마지막에 짧은 문장 두 개(파일 행 넣기, 덱 이미지 상태 바꾸기)만 보낸다.
 */
@Component
public class ImageProcessor {

	private static final Logger log = LoggerFactory.getLogger(ImageProcessor.class);

	private final ImageStorage storage;

	private final ImageConverter converter;

	private final ImageFileRepository imageFiles;

	private final DeckImageRepository deckImages;

	ImageProcessor(ImageStorage storage, ImageConverter converter, ImageFileRepository imageFiles,
			DeckImageRepository deckImages) {
		this.storage = storage;
		this.converter = converter;
		this.imageFiles = imageFiles;
		this.deckImages = deckImages;
	}

	/** 처리 스레드가 부른다. 어떻게 끝나든 덱 이미지는 READY나 FAILED가 되고, 올린 임시 파일은 지운다. */
	public void run(long deckImageId) {
		try {
			process(deckImageId);
		}
		catch (ImageRejectedException rejected) {
			log.info("이미지 {} 거부: {} ({})", deckImageId, rejected.reason(), rejected.getMessage());
			deckImages.markFailed(deckImageId, rejected.reason().name(), Instant.now());
		}
		catch (RuntimeException unexpected) {
			// 파일이 아니라 서버 쪽 문제(저장소 장애 등)다. 이유 없이 FAILED로 두고 원인은 로그에 남긴다.
			log.error("이미지 {} 처리 실패", deckImageId, unexpected);
			deckImages.markFailed(deckImageId, null, Instant.now());
		}
		finally {
			storage.deleteUpload(ImageStorage.uploadKey(deckImageId));
		}
	}

	/**
	 * 순서가 중요하다: 크기별 파일과 원본을 먼저 저장하고, 파일 행을 넣고, 마지막에 READY로 바꾼다.
	 * READY인 이미지는 항상 파일이 있다. 중간에 죽으면 저장소에 주인 없는 파일만 남고(이름이 내용 해시라 다음에 그대로 덮인다) DB는 깨끗하다.
	 */
	void process(long deckImageId) {
		String uploadKey = ImageStorage.uploadKey(deckImageId);
		Original original = storage.download(uploadKey);
		String contentHash = sha256Hex(original.bytes());

		Converted converted = converter.convert(original.bytes());
		converted.variants()
			.forEach((width, webp) -> storage.putVariant(ImageFile.variantKey(contentHash, width), webp));
		String originalKey = ImageStorage.originalKey(contentHash);
		storage.keepOriginal(uploadKey, original.eTag(), originalKey);

		ImageFile file = imageFiles.save(new ImageFile(contentHash, originalKey, converted.width(),
				converted.height(), converted.dominantColor(), Instant.now()));
		deckImages.markReady(deckImageId, file, Instant.now());
	}

	static String sha256Hex(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		}
		catch (NoSuchAlgorithmException e) {
			// SHA-256은 모든 JVM이 반드시 제공한다.
			throw new IllegalStateException(e);
		}
	}

}
