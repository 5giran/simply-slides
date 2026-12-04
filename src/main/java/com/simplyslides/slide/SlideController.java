package com.simplyslides.slide;

import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.simplyslides.deck.Deck;
import com.simplyslides.deck.DeckETag;
import com.simplyslides.deck.SlideView;
import com.simplyslides.slide.SlideService.SlideChange;
import com.simplyslides.slide.SlideService.SlideOrderChange;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

/**
 * 슬라이드 API. 어떤 덱인지는 편집 토큰이 정한다(@AuthenticationPrincipal).
 * 모든 수정은 If-Match(덱 버전)가 필요하고, 성공하면 새 버전을 ETag로 돌려준다.
 * 내용은 부분 수정이 아니라 통째로 받는다. 레이아웃 규칙은 슬라이드 전체를 보고 검증하기 때문이다.
 */
@RestController
@RequestMapping("/api/deck/slides")
class SlideController {

	record AddSlideRequest(@NotNull(message = "REQUIRED") Layout layout,
			@NotNull(message = "REQUIRED") JsonNode content, Integer position) {
	}

	record ReplaceSlideRequest(@NotNull(message = "REQUIRED") Layout layout,
			@NotNull(message = "REQUIRED") JsonNode content) {
	}

	record MoveSlideRequest(@NotNull(message = "REQUIRED") Integer position) {
	}

	private final SlideService slideService;

	SlideController(SlideService slideService) {
		this.slideService = slideService;
	}

	@PostMapping
	ResponseEntity<SlideView> add(@AuthenticationPrincipal Deck deck,
			@RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
			@Valid @RequestBody AddSlideRequest request) {
		SlideChange change = slideService.add(deck.getId(), DeckETag.requireIfMatch(ifMatch), request.layout(),
				request.content(), request.position());
		return ResponseEntity.status(HttpStatus.CREATED)
			.eTag(DeckETag.of(change.deckVersion()))
			.body(SlideView.of(change.slide()));
	}

	@PutMapping("/{slideId}")
	ResponseEntity<SlideView> replace(@AuthenticationPrincipal Deck deck,
			@RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
			@PathVariable long slideId, @Valid @RequestBody ReplaceSlideRequest request) {
		SlideChange change = slideService.replace(deck.getId(), DeckETag.requireIfMatch(ifMatch), slideId,
				request.layout(), request.content());
		return ResponseEntity.ok().eTag(DeckETag.of(change.deckVersion())).body(SlideView.of(change.slide()));
	}

	@DeleteMapping("/{slideId}")
	ResponseEntity<Void> delete(@AuthenticationPrincipal Deck deck,
			@RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
			@PathVariable long slideId) {
		long newVersion = slideService.delete(deck.getId(), DeckETag.requireIfMatch(ifMatch), slideId);
		return ResponseEntity.noContent().eTag(DeckETag.of(newVersion)).build();
	}

	// 순서 변경은 내용 수정과 검증 규칙도, 영향 범위(한 장 vs 여러 장)도 달라서 경로를 따로 둔다.
	@PutMapping("/{slideId}/position")
	ResponseEntity<List<SlideOrder>> move(@AuthenticationPrincipal Deck deck,
			@RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
			@PathVariable long slideId, @Valid @RequestBody MoveSlideRequest request) {
		SlideOrderChange change = slideService.move(deck.getId(), DeckETag.requireIfMatch(ifMatch), slideId,
				request.position());
		return ResponseEntity.ok().eTag(DeckETag.of(change.deckVersion())).body(change.order());
	}

}
