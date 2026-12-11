package com.simplyslides.stock;

import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.simplyslides.deck.Deck;
import com.simplyslides.ratelimit.RateLimitTarget;
import com.simplyslides.ratelimit.RateLimited;

/**
 * 무료 소재 검색 API. 편집 토큰이 있어야 한다(SecurityConfig): 아무나 우리 서버를 Pixabay 무료 프록시로 쓰면 한도가 바닥난다.
 * 덱의 내용과는 무관해서 경로가 /api/deck 아래가 아니다. 고른 사진을 덱에 넣는 것은 이미지 API(POST /api/deck/images/pixabay)다.
 */
@RestController
class StockController {

	private final StockPhotoService stockPhotos;

	StockController(StockPhotoService stockPhotos) {
		this.stockPhotos = stockPhotos;
	}

	// deck은 쓰지 않는다. 편집 토큰으로 인증된 요청만 여기에 온다는 것을 보이려고 받는다.
	@RateLimited(RateLimitTarget.STOCK_SEARCH)
	@GetMapping("/api/stock-photos")
	SearchResult search(@AuthenticationPrincipal Deck deck, @RequestParam(required = false) @Nullable String query,
			@RequestParam(defaultValue = "1") int page) {
		return stockPhotos.search(query, page);
	}

}
