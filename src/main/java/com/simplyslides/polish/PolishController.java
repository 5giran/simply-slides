package com.simplyslides.polish;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.simplyslides.deck.Deck;
import com.simplyslides.polish.PolishService.Suggestion;
import com.simplyslides.slide.Layout;
import com.simplyslides.slide.SlideContents;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 글 다듬기 API. 어떤 덱인지는 편집 토큰이 정한다(@AuthenticationPrincipal).
 * 요청 본문이 없다. 서버가 저장된 글을 읽는다. 아무것도 바꾸지 않아서 If-Match를 받지 않고 ETag도 주지 않는다.
 * 응답의 slides는 슬라이드 수정(PUT)·추가(POST) 요청의 본문과 같은 모양이다. 받아들이는 화면은 그대로 보내면 된다.
 */
@RestController
class PolishController {

	record SuggestedSlideView(Layout layout, @JsonRawValue String content) {
	}

	record PolishView(String text, List<SuggestedSlideView> slides) {

		static PolishView of(Suggestion suggestion) {
			return new PolishView(suggestion.text(),
					suggestion.slides()
						.stream()
						.map(slide -> new SuggestedSlideView(slide.layout(), SlideContents.toJson(slide.content())))
						.toList());
		}

	}

	private final PolishService polishService;

	PolishController(PolishService polishService) {
		this.polishService = polishService;
	}

	@PostMapping("/api/deck/slides/{slideId}/polish")
	PolishView polish(@AuthenticationPrincipal Deck deck, @PathVariable long slideId, HttpServletRequest http) {
		// 누구의 횟수로 셀지는 요청 횟수 제한과 같은 값으로 정한다(운영에서는 nginx가 넘겨준 실제 클라이언트 IP).
		return PolishView.of(polishService.suggest(deck.getId(), slideId, http.getRemoteAddr()));
	}

}
