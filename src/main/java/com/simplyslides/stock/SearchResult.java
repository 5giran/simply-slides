package com.simplyslides.stock;

import java.util.List;

/**
 * 검색 응답. 검색할 수 없을 때도 에러가 아니라 빈 목록으로 답한다(화면의 나머지는 그대로 쓸 수 있다).
 * 대신 "결과가 없음"과 "지금 검색할 수 없음"을 available로 구분한다.
 */
public record SearchResult(boolean available, List<StockPhoto> photos) {

	static SearchResult of(List<StockPhoto> photos) {
		return new SearchResult(true, photos);
	}

	static SearchResult unavailable() {
		return new SearchResult(false, List.of());
	}

}
