package com.simplyslides.deck;

import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

import jakarta.servlet.http.HttpServletResponse;

/**
 * 공유 조회(읽기 전용). 경로의 공유 토큰이 곧 권한이라 Authorization 헤더가 필요 없다.
 */
@RestController
class ShareController {

	private final DeckReader deckReader;

	private final DeckUsageRecorder deckUsage;

	ShareController(DeckReader deckReader, DeckUsageRecorder deckUsage) {
		this.deckReader = deckReader;
		this.deckUsage = deckUsage;
	}

	/**
	 * 1) 덱 한 건 + 이미지 집계로 ETag를 만든다(쿼리 1개).
	 * 2) 요청의 If-None-Match와 같으면 304. 슬라이드를 읽지도, 본문을 만들지도 않는다.
	 * 3) 다르면 슬라이드와 이미지를 읽어 200.
	 */
	@GetMapping("/api/p/{shareToken}")
	@Nullable SharedDeckView get(@PathVariable String shareToken, WebRequest request, HttpServletResponse response) {
		SharedDeckHead deck = deckReader.findShared(shareToken);
		// 공유 조회도 이 덱이 "쓰인" 것이다(304로 답해도). 고치지 않고 보기만 하는 덱이 오래된 덱으로 지워지지 않게 한다.
		// 하루에 한 번만 DB에 쓴다. 그날 이미 기록한 덱이면 아무 문장도 나가지 않아서, 304는 쿼리 1개 그대로다.
		deckUsage.record(deck.id(), deck.lastUsedAt());
		// no-cache: 저장해 두되 쓸 때마다 서버에 바뀌었는지 물어보라는 뜻이다(그때 If-None-Match가 온다).
		// 직접 정하지 않으면 Spring Security가 no-store를 붙여 브라우저가 응답을 저장하지 않고, ETag가 쓰이지 않는다.
		response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noCache().getHeaderValue());
		// 응답에 ETag 헤더를 붙이고, If-None-Match와 같으면 상태를 304로 바꾼 뒤 true를 돌려준다.
		if (request.checkNotModified(deck.etag())) {
			return null;
		}
		return deckReader.readForShare(deck);
	}

}
