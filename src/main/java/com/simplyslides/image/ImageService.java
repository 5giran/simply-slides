package com.simplyslides.image;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.image.ImageStorage.UploadUrl;

/**
 * 업로드 URL 발급, 완료 알림, 이미지 조회. 파일 바이트는 이 서버를 거치지 않는다.
 * 브라우저가 presigned URL로 저장소에 바로 올리고, 서버는 올라왔는지만 확인한다.
 */
@Service
public class ImageService {

	// 요청할 때 받는 형식. 실제 내용은 처리할 때 파일 앞부분(매직 바이트)으로 다시 확인한다.
	static final Set<String> ALLOWED_CONTENT_TYPES = Set.of("image/jpeg", "image/png", "image/webp");

	public record IssuedUpload(long id, String uploadUrl, Instant expiresAt) {
	}

	private final DeckImageRepository deckImages;

	private final ImageStorage storage;

	private final ImageProcessingQueue queue;

	private final MergedImages mergedImages;

	private final ImageProperties properties;

	ImageService(DeckImageRepository deckImages, ImageStorage storage, ImageProcessingQueue queue,
			MergedImages mergedImages, ImageProperties properties) {
		this.deckImages = deckImages;
		this.storage = storage;
		this.queue = queue;
		this.mergedImages = mergedImages;
		this.properties = properties;
	}

	/**
	 * 덱 이미지를 UPLOADING으로 만들고, 그 이미지 자리에만 올릴 수 있는 주소를 내준다.
	 * 이미지 수는 세고 나서 넣으므로, 동시에 여러 요청이 오면 상한을 몇 장 넘을 수 있다(IP별 발급 횟수 제한이 그 폭을 묶는다).
	 */
	public IssuedUpload issueUpload(long deckId, String contentType, long size) {
		if (!ALLOWED_CONTENT_TYPES.contains(contentType)) {
			throw new ApiException(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "JPEG, PNG, WebP 이미지만 올릴 수 있습니다.");
		}
		if (size > properties.maxUploadSize().toBytes()) {
			throw new ApiException(ErrorCode.FILE_TOO_LARGE,
					"이미지는 %dMB까지 올릴 수 있습니다.".formatted(properties.maxUploadSize().toMegabytes()));
		}
		if (deckImages.countByDeckId(deckId) >= properties.maxImagesPerDeck()) {
			throw new ApiException(ErrorCode.DECK_LIMIT_EXCEEDED,
					"이미지는 덱 하나에 %d장까지입니다.".formatted(properties.maxImagesPerDeck()));
		}
		DeckImage image = deckImages.save(DeckImage.uploading(deckId, Instant.now()));
		UploadUrl upload = storage.presignUpload(ImageStorage.uploadKey(image.getId()), contentType, size,
				properties.uploadUrlTtl());
		return new IssuedUpload(image.getId(), upload.url().toString(), upload.expiresAt());
	}

	/**
	 * 업로드 완료 알림. 파일이 저장소에 있으면 PROCESSING으로 바꾸고 처리 대기열에 넣는다.
	 * 이미 넘어간 이미지에 알림이 또 오면(재전송) 아무것도 하지 않고 지금 상태를 돌려준다.
	 * 대기열이 가득 차면 503과 Retry-After로 거절한다. 상태는 UPLOADING으로 남아서 같은 알림을 다시 보내면 된다.
	 * 저장소 확인(HEAD)은 트랜잭션 밖에서 한다. 외부 호출을 기다리는 동안 DB 커넥션을 잡지 않는다.
	 */
	public ImageView complete(long deckId, long imageId) {
		DeckImage image = find(deckId, imageId);
		if (image.getStatus() != ImageStatus.UPLOADING) {
			return view(image);
		}
		storage.uploadedSize(ImageStorage.uploadKey(imageId))
			.orElseThrow(() -> new ApiException(ErrorCode.UPLOAD_NOT_FOUND, "올린 파일을 찾을 수 없습니다. 다시 올려 주세요."));
		// 같은 알림이 동시에 둘 와도 PROCESSING으로 바꾼(1행) 요청 하나만 대기열에 넣는다.
		if (deckImages.markProcessing(imageId, Instant.now()) == 1 && !queue.submit(imageId)) {
			// 대기열이 가득 찼다. 받지 않은 것이므로 UPLOADING으로 되돌린다. 올린 파일은 그대로라서 알림만 다시 보내면 된다.
			deckImages.revertToUploading(imageId, Instant.now());
			throw new ApiException(ErrorCode.QUEUE_FULL, "이미지 처리가 밀려 있습니다. 잠시 뒤 다시 시도해 주세요.",
					properties.processing().retryAfter());
		}
		return ImageView.processing(image);
	}

	public List<ImageView> list(long deckId) {
		return deckImages.findWithFileByDeckId(deckId).stream().map(this::view).toList();
	}

	public ImageView get(long deckId, long imageId) {
		return view(find(deckId, imageId));
	}

	/**
	 * 같은 덱의 먼저 있던 이미지로 합쳐진 ID면 그 이미지를 돌려준다. 응답의 id가 요청한 id와 다르고, 화면은 응답의 id를 쓴다.
	 * 합쳐진 쪽을 찾을 때도 덱 조건이 붙으므로 다른 덱의 이미지가 보이는 일은 없다.
	 */
	private DeckImage find(long deckId, long imageId) {
		return deckImages.findWithFileByIdAndDeckId(imageId, deckId)
			.or(() -> mergedImages.existingId(imageId)
				.flatMap(existingId -> deckImages.findWithFileByIdAndDeckId(existingId, deckId)))
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "이미지를 찾을 수 없습니다."));
	}

	private ImageView view(DeckImage image) {
		return ImageView.of(image, properties.publicBaseUrl());
	}

}
