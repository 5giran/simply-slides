package com.simplyslides.draft;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.simplyslides.deck.DeckETag;
import com.simplyslides.deck.DeckService.CreatedDeck;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 메모 초안 API. 덱을 새로 만드는 요청이라 편집 토큰이 없다(POST /api/decks와 같다).
 * 응답도 POST /api/decks와 같은 모양이다. 화면은 어느 쪽으로 만들었든 같은 코드로 편집 화면을 연다.
 */
@RestController
class DraftController {

	// 메모의 모양(비었는가, 너무 긴가)은 여기서 걸러진다. 걸러진 요청은 LLM까지 가지 않고 하루 횟수에도 들어가지 않는다.
	record DraftRequest(
			@NotBlank(message = "REQUIRED") @Size(max = DraftRules.MAX_MEMO_CHARS, message = "TOO_LONG") String memo) {
	}

	private final DraftService draftService;

	DraftController(DraftService draftService) {
		this.draftService = draftService;
	}

	@PostMapping("/api/decks/draft")
	ResponseEntity<CreatedDeck> create(@Valid @RequestBody DraftRequest request, HttpServletRequest http) {
		// 누구의 횟수로 셀지는 요청 횟수 제한과 같은 값으로 정한다(운영에서는 nginx가 넘겨준 실제 클라이언트 IP).
		CreatedDeck created = draftService.create(request.memo(), http.getRemoteAddr());
		return ResponseEntity.status(HttpStatus.CREATED).eTag(DeckETag.of(created.deck().version())).body(created);
	}

}
