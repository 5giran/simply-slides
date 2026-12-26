package com.simplyslides.image;

import java.net.URI;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.common.error.Violation;
import com.simplyslides.deck.DeckVersionUpdater;
import com.simplyslides.image.ImageStorage.UploadUrl;
import com.simplyslides.slide.ImageSlot;
import com.simplyslides.slide.SlideContents;
import com.simplyslides.slide.SlideRepository;
import com.simplyslides.stock.StockDownloadException;
import com.simplyslides.stock.StockOriginal;
import com.simplyslides.stock.StockPhotoService;
import com.simplyslides.urlimport.UrlDownloadException;
import com.simplyslides.urlimport.UrlImageDownloader;
import com.simplyslides.urlimport.UrlImportProperties;
import com.simplyslides.urlimport.UrlImportQueue;

/**
 * 업로드 URL 발급, 완료 알림, Pixabay에서 가져오기, 이미지 조회, 삭제(사용자의 삭제와 예약 정리).
 * 업로드한 파일의 바이트는 이 서버를 거치지 않는다. 브라우저가 presigned URL로 저장소에 바로 올리고, 서버는 올라왔는지만 확인한다.
 * Pixabay 사진만 서버가 내려받는다(처리 스레드에서). 받은 뒤의 처리는 업로드와 같다.
 * 주소로 가져오는 이미지도 서버가 내려받는다. 이쪽은 URL 가져오기 전용 대기열에서 받고, 다 받은 파일을 처리 대기열로 넘긴다.
 */
@Service
public class ImageService {

	private static final Logger log = LoggerFactory.getLogger(ImageService.class);

	// 요청할 때 받는 형식. 실제 내용은 처리할 때 파일 앞부분(매직 바이트)으로 다시 확인한다.
	static final Set<String> ALLOWED_CONTENT_TYPES = Set.of("image/jpeg", "image/png", "image/webp");

	public record IssuedUpload(long id, String uploadUrl, Instant expiresAt) {
	}

	private final DeckImageRepository deckImages;

	private final SlideRepository slides;

	private final DeckVersionUpdater deckVersionUpdater;

	private final ImageStorage storage;

	private final ImageProcessingQueue queue;

	private final MergedImages mergedImages;

	private final ImageProperties properties;

	private final StockPhotoService stockPhotos;

	private final UrlImageDownloader urlImages;

	private final UrlImportQueue urlImports;

	private final UrlImportProperties urlImportProperties;

	ImageService(DeckImageRepository deckImages, SlideRepository slides, DeckVersionUpdater deckVersionUpdater,
			ImageStorage storage, ImageProcessingQueue queue, MergedImages mergedImages, ImageProperties properties,
			StockPhotoService stockPhotos, UrlImageDownloader urlImages, UrlImportQueue urlImports,
			UrlImportProperties urlImportProperties) {
		this.stockPhotos = stockPhotos;
		this.urlImages = urlImages;
		this.urlImports = urlImports;
		this.urlImportProperties = urlImportProperties;
		this.deckImages = deckImages;
		this.slides = slides;
		this.deckVersionUpdater = deckVersionUpdater;
		this.storage = storage;
		this.queue = queue;
		this.mergedImages = mergedImages;
		this.properties = properties;
	}

	/**
	 * 덱 이미지를 UPLOADING으로 만들고, 그 이미지 자리에만 올릴 수 있는 주소를 내준다.
	 */
	public IssuedUpload issueUpload(long deckId, String contentType, long size) {
		if (!ALLOWED_CONTENT_TYPES.contains(contentType)) {
			throw new ApiException(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "JPEG, PNG, WebP 이미지만 올릴 수 있습니다.");
		}
		if (size > properties.maxUploadSize().toBytes()) {
			throw new ApiException(ErrorCode.FILE_TOO_LARGE,
					"이미지는 %dMB까지 올릴 수 있습니다.".formatted(properties.maxUploadSize().toMegabytes()));
		}
		requireRoom(deckId);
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

	/**
	 * Pixabay 사진을 덱에 가져온다. 요청은 사진 ID만 준다. 주소와 작가 정보는 서버가 Pixabay(또는 캐시)에서 받는다.
	 * 여기서 하는 것은 사진 조회까지다. 내려받기는 처리 대기열의 작업이 하고(fetchFromPixabay), 요청은 202로 바로 끝난다.
	 * 덱 이미지는 조회가 성공한 뒤에 만든다. 없는 사진(404), Pixabay 장애(503), 가득 찬 대기열(503)에는 행이 남지 않는다.
	 * 사진 조회(외부 호출, 최대 3초)는 트랜잭션 밖이다. 기다리는 동안 DB 커넥션을 잡지 않는다.
	 */
	public ImageView importFromPixabay(long deckId, long photoId) {
		// 상한을 먼저 본다. 이미 가득 찬 덱이 Pixabay 한도를 쓰지 않게 한다.
		requireRoom(deckId);
		StockOriginal original = stockPhotos.find(photoId);
		DeckImage image = deckImages.save(DeckImage.fromPixabay(deckId, original.authorName(), original.authorUrl(),
				original.sourceUrl(), Instant.now()));
		long imageId = image.getId();
		if (!queue.submit(imageId, () -> fetchFromPixabay(imageId, photoId, original))) {
			// 대기열이 가득 찼다. 받지 않은 것이므로 방금 만든 행을 지운다. 화면은 잠시 뒤 같은 요청을 다시 보낸다.
			deckImages.deleteProcessing(imageId);
			throw new ApiException(ErrorCode.QUEUE_FULL, "이미지 처리가 밀려 있습니다. 잠시 뒤 다시 시도해 주세요.",
					properties.processing().retryAfter());
		}
		return ImageView.processing(image);
	}

	/**
	 * 처리 스레드가 처리 직전에 부른다. Pixabay에서 내려받은 파일을 브라우저가 올린 파일과 같은 자리에 둔다.
	 * 그 뒤는 업로드와 같은 길이다(형식 확인, 해시, 변환, 원본 보관). 처리 코드에 출처별 갈래를 만들지 않으려고 이렇게 했다.
	 * 내려받기 실패는 이유(DOWNLOAD_FAILED)가 있는 FAILED가 된다. 그 밖의 예외(저장소 장애)도 처리기가 FAILED로 끝낸다.
	 */
	private void fetchFromPixabay(long imageId, long photoId, StockOriginal original) {
		byte[] bytes;
		try {
			bytes = stockPhotos.download(photoId, original);
		}
		catch (StockDownloadException failed) {
			throw new ImageRejectedException(ImageFailureReason.DOWNLOAD_FAILED, failed.getMessage());
		}
		storage.putUpload(ImageStorage.uploadKey(imageId), bytes);
	}

	/**
	 * 이미지 주소에서 덱으로 가져온다. 요청 스레드는 주소의 형식만 본다(이름을 풀거나 접속하지 않는다).
	 * 내려받기는 URL 가져오기 대기열의 작업이 하고(fetchFromUrl), 요청은 202로 바로 끝난다.
	 * 내부 주소인지(BLOCKED_ADDRESS)와 내려받기의 성패(DOWNLOAD_FAILED)는 덱 이미지의 상태로 남는다. 화면은 상태 조회로 안다.
	 * 형식이 틀린 주소(400), 가득 찬 덱(400), 가득 찬 대기열(503)에는 행이 남지 않는다.
	 */
	public ImageView importFromUrl(long deckId, String url) {
		URI address;
		try {
			address = UrlImageDownloader.parse(url);
		}
		catch (UrlDownloadException invalid) {
			throw new ApiException(ErrorCode.VALIDATION_FAILED, "http나 https로 시작하는 이미지 주소만 가져올 수 있습니다.",
					List.of(new Violation("url", "INVALID")));
		}
		requireRoom(deckId);
		DeckImage image = deckImages.save(DeckImage.fromUrl(deckId, Instant.now()));
		long imageId = image.getId();
		if (!urlImports.submit(() -> fetchFromUrl(imageId, address))) {
			// 대기열이 가득 찼다. 받지 않은 것이므로 방금 만든 행을 지운다. 화면은 잠시 뒤 같은 요청을 다시 보낸다.
			deckImages.deleteProcessing(imageId);
			throw new ApiException(ErrorCode.QUEUE_FULL, "이미지 가져오기가 밀려 있습니다. 잠시 뒤 다시 시도해 주세요.",
					urlImportProperties.retryAfter());
		}
		return ImageView.processing(image);
	}

	/**
	 * URL 가져오기 대기열의 스레드가 부른다. 내려받은 파일을 브라우저가 올린 파일과 같은 자리에 두고 처리 대기열에 넣는다.
	 * 그 뒤는 업로드와 같은 길이다(형식 확인, 해시, 변환, 원본 보관).
	 * 어떻게 끝나든 덱 이미지가 PROCESSING에 남지 않게 한다. 남으면 화면이 끝없이 기다린다.
	 * 주소는 로그에 호스트까지만 남긴다(예외의 이유에 경로와 쿼리가 없다). 쿼리에 서명이나 토큰이 들어 있을 수 있다.
	 */
	private void fetchFromUrl(long imageId, URI address) {
		String uploadKey = ImageStorage.uploadKey(imageId);
		try {
			byte[] file = urlImages.download(address);
			log.info("이미지 {} 가져옴: {}://{} ({}바이트)", imageId, address.getScheme(), address.getHost(), file.length);
			storage.putUpload(uploadKey, file);
			if (!queue.submit(imageId)) {
				// 받는 동안 처리 대기열이 가득 찼다. 파일의 문제가 아니라서 이유 없이 FAILED로 둔다. 다시 가져오면 된다.
				log.warn("이미지 {}: 처리 대기열이 가득 차서 가져온 파일을 처리하지 못함", imageId);
				storage.deleteUpload(uploadKey);
				deckImages.markFailed(imageId, null, Instant.now());
			}
		}
		catch (UrlDownloadException failed) {
			ImageFailureReason reason = failed.blockedAddress() ? ImageFailureReason.BLOCKED_ADDRESS
					: ImageFailureReason.DOWNLOAD_FAILED;
			log.info("이미지 {} 가져오기 실패: {} ({}://{} {})", imageId, reason, address.getScheme(), address.getHost(),
					failed.getMessage());
			deckImages.markFailed(imageId, reason.name(), Instant.now());
		}
		catch (RuntimeException failed) {
			// 저장소 장애처럼 서버 쪽 문제다. 이유 없이 FAILED로 두고 원인은 로그에 남긴다.
			log.error("이미지 {} 가져오기 실패", imageId, failed);
			deckImages.markFailed(imageId, null, Instant.now());
		}
	}

	public List<ImageView> list(long deckId) {
		return deckImages.findWithFileByDeckId(deckId).stream().map(this::view).toList();
	}

	public ImageView get(long deckId, long imageId) {
		return view(find(deckId, imageId));
	}

	/**
	 * 덱 이미지 한 건을 지우고 새 덱 버전을 돌려준다. 지우는 것은 덱 이미지 행뿐이다.
	 * 이미지 파일 행과 저장소의 파일은 다른 덱이 함께 쓸 수 있어서 남긴다.
	 *
	 * 순서가 중요하다.
	 * 1) 덱 버전 올리기. 이 UPDATE가 덱 행 잠금을 잡는다. 슬라이드 저장도 같은 UPDATE를 먼저 하므로 두 요청은 여기서 줄을 선다.
	 *    그래서 2)의 "쓰이는지 검사"와 3)의 삭제 사이에 이 이미지를 넣는 슬라이드 저장이 끼어들 수 없다.
	 *    늦게 온 쪽은 버전이 이미 달라져 412를 받는다.
	 * 2) 이 덱의 이미지인지(아니면 404), 슬라이드가 쓰는지(쓰면 409).
	 * 3) 처리 중이 아닐 때만 삭제(0행이면 409).
	 * 2나 3에서 거절되면 트랜잭션이 통째로 취소되어 버전도 오르지 않는다.
	 */
	@Transactional
	public long delete(long deckId, long expectedVersion, long imageId) {
		long newVersion = deckVersionUpdater.increase(deckId, expectedVersion);
		if (!deckImages.existsByIdAndDeckId(imageId, deckId)) {
			throw new ApiException(ErrorCode.NOT_FOUND, "이미지를 찾을 수 없습니다.");
		}
		if (usedBySlides(deckId).contains(imageId)) {
			throw new ApiException(ErrorCode.IMAGE_IN_USE, "슬라이드가 쓰고 있는 이미지입니다. 슬라이드에서 뺀 뒤 지워 주세요.");
		}
		if (deckImages.deleteUnlessProcessing(imageId, deckId) == 0) {
			throw new ApiException(ErrorCode.IMAGES_PROCESSING, "처리 중인 이미지는 지울 수 없습니다. 처리가 끝난 뒤 다시 시도해 주세요.");
		}
		return newVersion;
	}

	/**
	 * 예약 정리(ImageCleanupJob)가 부른다. 덱 하나의 후보 중 슬라이드가 쓰지 않는 것을 지우고, 지운 행 수를 돌려준다.
	 * 후보는 status 상태가 된 지 오래된(before보다 앞선) 이 덱의 이미지다.
	 *
	 * 사용자의 삭제(delete)와 순서는 같고, 첫 단계만 다르다.
	 * 1) 덱 행 잠금. 버전은 올리지 않는다. 사용자가 시킨 일이 아니라서, 올리면 편집 중인 사용자의 다음 저장이 412가 된다.
	 *    잠금은 필요하다. 슬라이드 저장은 이미지가 이 덱의 것인지만 보므로 FAILED인 이미지도 넣을 수 있다.
	 *    잠그지 않으면 2)와 3) 사이에 그 저장이 끼어들어, 슬라이드가 없는 이미지를 가리키게 된다.
	 * 2) 슬라이드가 쓰는 이미지는 후보에서 뺀다.
	 * 3) 지금도 조건에 맞는 것만 삭제. 후보를 읽은 뒤에 완료 알림이 와서 처리로 넘어간 이미지는 남는다.
	 * 잠금을 먼저 잡고 읽으므로 2)는 앞서 끝난 저장을 본다. 뒤에 오는 저장은 3)이 커밋된 뒤에 검사해서 없는 이미지로 거절된다(400).
	 */
	@Transactional
	public int removeStale(long deckId, Collection<Long> candidateIds, ImageStatus status, Instant before) {
		if (!deckVersionUpdater.lock(deckId)) {
			// 덱이 그 사이 지워졌다. 덱 이미지는 덱과 함께 지워졌다(FK의 ON DELETE CASCADE).
			return 0;
		}
		Set<Long> used = usedBySlides(deckId);
		List<Long> unused = candidateIds.stream().filter(id -> !used.contains(id)).toList();
		if (unused.isEmpty()) {
			return 0;
		}
		return deckImages.deleteStale(deckId, unused, status, before);
	}

	/**
	 * 이 덱의 슬라이드를 쿼리 한 번으로 읽어 내용(JSON)의 이미지 칸을 본다.
	 * JSON 안을 SQL로 검색하지 않는다. 칸의 위치가 레이아웃마다 달라서(구성원은 목록 안) 조건이 레이아웃 수만큼 늘고 인덱스도 타지 않는다.
	 * 덱당 슬라이드 수에 상한(100장)이 있어 읽는 양이 묶여 있다.
	 */
	private Set<Long> usedBySlides(long deckId) {
		return slides.findByDeckIdOrderByPosition(deckId)
			.stream()
			.flatMap(slide -> SlideContents.fromJson(slide.getLayout(), slide.getContent()).imageSlots().stream())
			.map(ImageSlot::imageId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());
	}

	// 이미지 수는 세고 나서 넣으므로, 동시에 여러 요청이 오면 상한을 몇 장 넘을 수 있다(IP별 요청 횟수 제한이 그 폭을 묶는다).
	private void requireRoom(long deckId) {
		if (deckImages.countByDeckId(deckId) >= properties.maxImagesPerDeck()) {
			throw new ApiException(ErrorCode.DECK_LIMIT_EXCEEDED,
					"이미지는 덱 하나에 %d장까지입니다.".formatted(properties.maxImagesPerDeck()));
		}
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
