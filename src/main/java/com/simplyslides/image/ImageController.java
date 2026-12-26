package com.simplyslides.image;

import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.simplyslides.deck.Deck;
import com.simplyslides.deck.DeckETag;
import com.simplyslides.image.ImageService.IssuedUpload;
import com.simplyslides.ratelimit.RateLimitTarget;
import com.simplyslides.ratelimit.RateLimited;
import com.simplyslides.urlimport.UrlImageDownloader;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 이미지 API. 업로드는 2단계다: 주소 발급 → (브라우저가 저장소에 바로 PUT) → 완료 알림.
 * Pixabay 사진은 한 번에 가져온다: 사진 ID를 보내면 서버가 내려받는다.
 * 주소로 가져오기도 한 번이다: 이미지 주소를 보내면 서버가 내려받는다.
 * 처리는 비동기라서, 화면은 완료 알림이나 가져오기 요청 뒤에 이미지 하나의 상태를 주기적으로 조회한다.
 * 이미지 요청 가운데 삭제만 덱 버전을 올린다(If-Match). 올리기와 처리는 덱 버전과 무관하다.
 */
@RestController
class ImageController {

	record UploadRequest(@NotBlank(message = "REQUIRED") String contentType,
			@NotNull(message = "REQUIRED") @Positive(message = "INVALID") Long size) {
	}

	// 사진 ID만 받는다. 주소와 작가 정보는 서버가 Pixabay에서 받는다(요청에 다른 칸을 넣어도 읽지 않는다).
	record PixabayImportRequest(@NotNull(message = "REQUIRED") @Positive(message = "INVALID") Long photoId) {
	}

	// 주소 하나만 받는다. 형식(http·https, 기본 포트)은 서비스가 보고, 내부 주소인지는 내려받는 작업이 본다.
	record UrlImportRequest(@NotBlank(message = "REQUIRED") @Size(max = UrlImageDownloader.MAX_URL_LENGTH, message = "TOO_LONG") String url) {
	}

	private final ImageService imageService;

	ImageController(ImageService imageService) {
		this.imageService = imageService;
	}

	@RateLimited(RateLimitTarget.UPLOAD_URL)
	@PostMapping("/api/deck/images/uploads")
	@ResponseStatus(HttpStatus.CREATED)
	IssuedUpload issueUpload(@AuthenticationPrincipal Deck deck, @Valid @RequestBody UploadRequest request) {
		return imageService.issueUpload(deck.getId(), request.contentType(), request.size());
	}

	@PostMapping("/api/deck/images/{imageId}/complete")
	@ResponseStatus(HttpStatus.ACCEPTED)
	ImageView complete(@AuthenticationPrincipal Deck deck, @PathVariable long imageId) {
		return imageService.complete(deck.getId(), imageId);
	}

	// 무료 소재 검색(GET /api/stock-photos)에서 고른 사진을 덱에 넣는다. 응답은 완료 알림과 같은 모양이다(상태 PROCESSING).
	@RateLimited(RateLimitTarget.STOCK_IMPORT)
	@PostMapping("/api/deck/images/pixabay")
	@ResponseStatus(HttpStatus.ACCEPTED)
	ImageView importFromPixabay(@AuthenticationPrincipal Deck deck, @Valid @RequestBody PixabayImportRequest request) {
		return imageService.importFromPixabay(deck.getId(), request.photoId());
	}

	// 이미지 주소를 보내면 서버가 내려받는다. 응답은 완료 알림과 같은 모양이다(상태 PROCESSING). 결과는 상태 조회로 안다.
	@RateLimited(RateLimitTarget.URL_IMPORT)
	@PostMapping("/api/deck/images/url")
	@ResponseStatus(HttpStatus.ACCEPTED)
	ImageView importFromUrl(@AuthenticationPrincipal Deck deck, @Valid @RequestBody UrlImportRequest request) {
		return imageService.importFromUrl(deck.getId(), request.url());
	}

	@GetMapping("/api/deck/images")
	List<ImageView> list(@AuthenticationPrincipal Deck deck) {
		return imageService.list(deck.getId());
	}

	@GetMapping("/api/deck/images/{imageId}")
	ImageView get(@AuthenticationPrincipal Deck deck, @PathVariable long imageId) {
		return imageService.get(deck.getId(), imageId);
	}

	// 삭제는 덱을 바꾸는 요청이라 슬라이드 수정처럼 If-Match(덱 버전)가 필요하고, 새 버전을 ETag로 돌려준다.
	@DeleteMapping("/api/deck/images/{imageId}")
	ResponseEntity<Void> delete(@AuthenticationPrincipal Deck deck,
			@RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
			@PathVariable long imageId) {
		long newVersion = imageService.delete(deck.getId(), DeckETag.requireIfMatch(ifMatch), imageId);
		return ResponseEntity.noContent().eTag(DeckETag.of(newVersion)).build();
	}

}
