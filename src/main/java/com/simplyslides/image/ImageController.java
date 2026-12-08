package com.simplyslides.image;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.simplyslides.deck.Deck;
import com.simplyslides.image.ImageService.IssuedUpload;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 이미지 API. 업로드는 2단계다: 주소 발급 → (브라우저가 저장소에 바로 PUT) → 완료 알림.
 * 처리는 비동기라서, 화면은 완료 알림 뒤에 이미지 하나의 상태를 주기적으로 조회한다.
 */
@RestController
class ImageController {

	record UploadRequest(@NotBlank(message = "REQUIRED") String contentType,
			@NotNull(message = "REQUIRED") @Positive(message = "INVALID") Long size) {
	}

	private final ImageService imageService;

	ImageController(ImageService imageService) {
		this.imageService = imageService;
	}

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

	@GetMapping("/api/deck/images")
	List<ImageView> list(@AuthenticationPrincipal Deck deck) {
		return imageService.list(deck.getId());
	}

	@GetMapping("/api/deck/images/{imageId}")
	ImageView get(@AuthenticationPrincipal Deck deck, @PathVariable long imageId) {
		return imageService.get(deck.getId(), imageId);
	}

}
