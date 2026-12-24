package com.simplyslides.deck;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.deck.DeckService.CreatedDeck;
import com.simplyslides.ratelimit.RateLimitTarget;
import com.simplyslides.ratelimit.RateLimited;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 덱 API. 만들기만 복수 경로(/api/decks)이고, 나머지는 단수 경로(/api/deck)다.
 * 단수 경로에는 덱 ID가 없다. 편집 토큰이 가리키는 덱(@AuthenticationPrincipal)이 곧 대상이다.
 */
@RestController
class DeckController {

	record CreateDeckRequest(
			@NotBlank(message = "REQUIRED") @Size(max = DeckService.MAX_TITLE_CHARS, message = "TOO_LONG") String title,
			@NotBlank(message = "REQUIRED") String coverTitle) {
	}

	/**
	 * 덱의 부분 수정. 보낸 칸만 바꾼다(없는 칸은 그대로).
	 *
	 * @param title 없어도 되지만, 보냈으면 빈 글자는 안 된다. @NotBlank는 없는 값(null)도 거절해서 쓰지 못한다.
	 *              그래서 "공백이 아닌 글자가 하나는 있다"를 정규식으로 적었다(@Pattern은 null을 통과시킨다).
	 * @param theme 테마의 이름. enum이 아니라 글자로 받아 Theme.of가 확인한다(목록에 없으면 400과 이유).
	 */
	record UpdateDeckRequest(
			@Pattern(regexp = "(?s).*\\S.*", message = "REQUIRED") @Size(max = DeckService.MAX_TITLE_CHARS, message = "TOO_LONG") @Nullable String title,
			@Nullable String theme) {
	}

	/** 바꾼 값과 새 덱 버전. 보내지 않은 칸은 응답에도 없다. */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	record UpdatedDeck(@Nullable String title, @Nullable Theme theme, long version) {
	}

	record NewEditToken(String editToken) {
	}

	record NewShareToken(String shareToken) {
	}

	private final DeckService deckService;

	private final DeckReader deckReader;

	DeckController(DeckService deckService, DeckReader deckReader) {
		this.deckService = deckService;
		this.deckReader = deckReader;
	}

	@RateLimited(RateLimitTarget.DECK_CREATE)
	@PostMapping("/api/decks")
	ResponseEntity<CreatedDeck> create(@Valid @RequestBody CreateDeckRequest request) {
		CreatedDeck created = deckService.create(request.title(), request.coverTitle());
		return ResponseEntity.status(HttpStatus.CREATED).eTag(DeckETag.of(created.deck().version())).body(created);
	}

	// 이 ETag가 다음 수정 요청의 If-Match 값이다.
	@GetMapping("/api/deck")
	ResponseEntity<DeckView> get(@AuthenticationPrincipal Deck deck) {
		return ResponseEntity.ok().eTag(DeckETag.of(deck.getVersion())).body(deckReader.readForEdit(deck));
	}

	// 제목과 테마를 함께 받는다. 둘 다 덱 한 행의 속성이고, 바꾸면 덱 버전이 한 번 오른다.
	@PatchMapping("/api/deck")
	ResponseEntity<UpdatedDeck> update(@AuthenticationPrincipal Deck deck,
			@RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
			@Valid @RequestBody UpdateDeckRequest request) {
		// 값이 틀리면 아무것도 저장하지 않고 여기서 400이다(제목과 함께 보낸 테마가 틀려도 제목은 바뀌지 않는다).
		Theme theme = request.theme() == null ? null : Theme.of(request.theme());
		if (request.title() == null && theme == null) {
			throw new ApiException(ErrorCode.VALIDATION_FAILED, "바꿀 값이 없습니다. title이나 theme을 보내 주세요.");
		}
		long newVersion = deckService.update(deck.getId(), DeckETag.requireIfMatch(ifMatch), request.title(), theme);
		return ResponseEntity.ok().eTag(DeckETag.of(newVersion)).body(new UpdatedDeck(request.title(), theme, newVersion));
	}

	@DeleteMapping("/api/deck")
	ResponseEntity<Void> delete(@AuthenticationPrincipal Deck deck,
			@RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
		deckService.delete(deck.getId(), DeckETag.requireIfMatch(ifMatch));
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/api/deck/edit-token")
	NewEditToken rotateEditToken(@AuthenticationPrincipal Deck deck) {
		return new NewEditToken(deckService.rotateEditToken(deck.getId()));
	}

	// 편집 토큰이 있어야 한다(/api/deck/** 는 인증 필수). 공유 링크만 받은 사람은 그 링크를 끊을 수 없다.
	@PostMapping("/api/deck/share-token")
	NewShareToken rotateShareToken(@AuthenticationPrincipal Deck deck) {
		return new NewShareToken(deckService.rotateShareToken(deck.getId()));
	}

}
