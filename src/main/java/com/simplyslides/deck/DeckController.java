package com.simplyslides.deck;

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

import com.simplyslides.deck.DeckService.CreatedDeck;
import com.simplyslides.ratelimit.RateLimitTarget;
import com.simplyslides.ratelimit.RateLimited;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

	record RenameDeckRequest(@NotBlank(message = "REQUIRED") @Size(max = DeckService.MAX_TITLE_CHARS, message = "TOO_LONG") String title) {
	}

	record RenamedDeck(String title, long version) {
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

	@PatchMapping("/api/deck")
	ResponseEntity<RenamedDeck> rename(@AuthenticationPrincipal Deck deck,
			@RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
			@Valid @RequestBody RenameDeckRequest request) {
		long newVersion = deckService.rename(deck.getId(), DeckETag.requireIfMatch(ifMatch), request.title());
		return ResponseEntity.ok().eTag(DeckETag.of(newVersion)).body(new RenamedDeck(request.title(), newVersion));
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
