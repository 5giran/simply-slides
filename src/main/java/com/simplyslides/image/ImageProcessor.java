package com.simplyslides.image;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import com.simplyslides.image.ImageConverter.Converted;
import com.simplyslides.image.ImageStorage.Original;

import jakarta.annotation.PreDestroy;

/**
 * 덱 이미지 한 건을 처리한다: (Pixabay 사진이면 먼저 내려받아 올린 파일 자리에 두기 →) 올린 파일 내려받기 → 내용 해시 → (처음 보는 파일이면) 크기별 WebP 변환·저장 → READY.
 * 트랜잭션으로 묶지 않는다. 내려받기·디코딩·올리기가 도는 몇 초 동안 DB 커넥션을 잡고 있지 않으려고,
 * DB에는 짧은 문장만 하나씩 보낸다(해시로 파일 찾기, 파일 행 넣기, 덱 이미지 상태 바꾸기).
 * 같은 파일이 동시에 처리되는 경우는 잠그지 않고 유니크 키 충돌로 정리한다.
 */
@Component
public class ImageProcessor {

	private static final Logger log = LoggerFactory.getLogger(ImageProcessor.class);

	private final ImageStorage storage;

	private final ImageConverter converter;

	private final ImageFileRepository imageFiles;

	private final DeckImageRepository deckImages;

	private final MergedImages mergedImages;

	private final Duration timeout;

	// 실제 작업이 도는 스레드. 대기열의 처리 스레드 하나가 작업 하나만 맡기므로 동시에 도는 수는 처리 스레드 수와 같다.
	private final ExecutorService tasks = Executors
		.newCachedThreadPool(Thread.ofPlatform().name("image-task-", 1).factory());

	ImageProcessor(ImageStorage storage, ImageConverter converter, ImageFileRepository imageFiles,
			DeckImageRepository deckImages, MergedImages mergedImages, ImageProperties properties) {
		this.storage = storage;
		this.converter = converter;
		this.imageFiles = imageFiles;
		this.deckImages = deckImages;
		this.mergedImages = mergedImages;
		this.timeout = properties.processing().timeout();
	}

	/**
	 * 대기열의 처리 스레드가 부른다. 어떻게 끝나든 덱 이미지는 READY나 FAILED가 되고, 올린 임시 파일은 지운다.
	 * 실제 작업은 다른 스레드에 맡기고 timeout만큼만 기다린다. 넘으면 그 스레드를 인터럽트한다.
	 * 인터럽트되면 cwebp 프로세스가 끝나고(scrimage) 저장소 호출도 끊긴다. 일하는 스레드가 스스로 시간을 잴 수는 없어서 스레드를 나눴다.
	 */
	public void run(long deckImageId) {
		run(deckImageId, () -> {
		});
	}

	/**
	 * prepare는 처리 전에 원본을 올린 파일 자리(uploads/{덱 이미지 ID})에 가져다 놓는 일이다(Pixabay에서 내려받기).
	 * 처리와 같은 스레드, 같은 시간 상한, 같은 실패 처리 안에서 돈다. prepare가 어떤 예외로 끝나도 덱 이미지는 FAILED가 된다.
	 */
	public void run(long deckImageId, Runnable prepare) {
		Future<?> task = tasks.submit(() -> {
			prepare.run();
			process(deckImageId);
		});
		try {
			task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (TimeoutException tooSlow) {
			task.cancel(true);
			log.warn("이미지 {} 처리가 {}초를 넘어 중단", deckImageId, timeout.toSeconds());
			deckImages.markFailed(deckImageId, ImageFailureReason.PROCESSING_TIMEOUT.name(), Instant.now());
		}
		catch (ExecutionException failed) {
			if (failed.getCause() instanceof ImageRejectedException rejected) {
				log.info("이미지 {} 거부: {} ({})", deckImageId, rejected.reason(), rejected.getMessage());
				deckImages.markFailed(deckImageId, rejected.reason().name(), Instant.now());
			}
			else {
				// 파일이 아니라 서버 쪽 문제(저장소 장애 등)다. 이유 없이 FAILED로 두고 원인은 로그에 남긴다.
				log.error("이미지 {} 처리 실패", deckImageId, failed.getCause());
				deckImages.markFailed(deckImageId, null, Instant.now());
			}
		}
		catch (InterruptedException shuttingDown) {
			// 서버가 내려가는 중이다. 상태는 PROCESSING으로 남고, 다음에 시작할 때 FAILED로 정리된다.
			task.cancel(true);
			Thread.currentThread().interrupt();
		}
		finally {
			storage.deleteUpload(ImageStorage.uploadKey(deckImageId));
		}
	}

	/**
	 * 같은 내용의 파일이 이미 있으면 변환하지 않고 그 파일을 쓴다.
	 * 파일 행은 크기별 파일과 원본이 저장소에 다 올라간 뒤에만 생기므로, 행이 있으면 파일도 있다.
	 */
	void process(long deckImageId) {
		String uploadKey = ImageStorage.uploadKey(deckImageId);
		Original original = storage.download(uploadKey);
		String contentHash = sha256Hex(original.bytes());

		ImageFile file = imageFiles.findByContentHash(contentHash)
			.orElseGet(() -> convertAndStore(uploadKey, original, contentHash));
		if (markReady(deckImageId, file)) {
			return;
		}
		// 찾아 둔 파일 행을 파일 정리(ImageFileCleanupJob)가 그 사이에 지웠다. 아무도 쓰지 않던 오래된 파일과 같은 사진이 마침 다시 올라온 경우다.
		// 저장소의 파일도 함께 지워졌으므로 처음 보는 사진처럼 다시 변환해 저장한다(올린 파일은 처리가 끝날 때까지 남아 있다).
		// 한 번만 다시 한다. 새로 만든 파일 행은 만든 지 하루가 지나야 정리 대상이 되므로, 두 번 연달아 지워질 수 없다.
		log.info("이미지 {}가 쓰려던 파일 {}이 정리되어 다시 변환", deckImageId, file.getId());
		ImageFile stored = imageFiles.findByContentHash(contentHash)
			.orElseGet(() -> convertAndStore(uploadKey, original, contentHash));
		if (!markReady(deckImageId, stored)) {
			throw new IllegalStateException("이미지 파일 " + stored.getId() + "이 다시 변환한 직후에 없어졌다");
		}
	}

	/**
	 * 순서가 중요하다: 크기별 파일과 원본을 먼저 저장하고, 마지막에 파일 행을 넣는다.
	 * 중간에 죽으면 저장소에 주인 없는 파일만 남고(이름이 내용 해시라 다음에 그대로 덮인다) DB는 깨끗하다.
	 * 같은 파일을 두 스레드가 동시에 처음 보면 둘 다 변환한다. 저장소에는 같은 이름에 같은 내용이 덮이고,
	 * 파일 행은 유니크 키(content_hash) 때문에 한쪽만 들어간다. 진 쪽은 이긴 쪽의 행을 읽어서 쓴다.
	 * 잠금으로 한쪽을 기다리게 하면 변환은 한 번으로 줄지만, 드문 경우를 위해 몇 초짜리 잠금을 관리해야 한다.
	 */
	private ImageFile convertAndStore(String uploadKey, Original original, String contentHash) {
		Converted converted = converter.convert(original.bytes());
		converted.variants()
			.forEach((width, webp) -> storage.putVariant(ImageFile.variantKey(contentHash, width), webp));
		String originalKey = ImageStorage.originalKey(contentHash);
		storage.keepOriginal(uploadKey, original.eTag(), originalKey);
		try {
			return imageFiles.saveAndFlush(new ImageFile(contentHash, originalKey, converted.width(),
					converted.height(), converted.dominantColor(), Instant.now()));
		}
		catch (DataIntegrityViolationException duplicate) {
			return imageFiles.findByContentHash(contentHash).orElseThrow(() -> duplicate);
		}
	}

	/**
	 * 덱 이미지를 이 파일에 잇고 READY로 바꾼다. 이 파일 행이 그 사이에 지워져서 잇지 못했으면 false를 돌려준다.
	 *
	 * 이 덱이 같은 파일을 이미 쓰고 있으면 유니크 키(deck_id, image_file_id)에 걸린다.
	 * 그때는 먼저 있던 덱 이미지를 쓰게 한다: 새 ID가 어디로 합쳐졌는지 기억해 두고 새 행을 지운다.
	 * 기억하기가 먼저다. 순서가 반대면 그 사이의 조회가 404를 받는다.
	 */
	private boolean markReady(long deckImageId, ImageFile file) {
		try {
			deckImages.markReady(deckImageId, file, Instant.now());
			return true;
		}
		catch (DataIntegrityViolationException conflict) {
			// 같은 예외가 두 경우에 온다. 파일 행이 없으면 FK에 걸린 것이고(파일 정리가 지웠다), 있으면 유니크 키에 걸린 것이다.
			if (!imageFiles.existsById(file.getId())) {
				return false;
			}
			DeckImage existing = deckImages.findById(deckImageId)
				.flatMap(image -> deckImages.findByDeckIdAndImageFile(image.getDeckId(), file))
				.orElseThrow(() -> conflict);
			mergedImages.remember(deckImageId, existing.getId());
			deckImages.deleteProcessing(deckImageId);
			return true;
		}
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

	@PreDestroy
	void shutdown() {
		tasks.shutdownNow();
	}

}
