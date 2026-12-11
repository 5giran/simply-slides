package com.simplyslides.stock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 무료 소재 검색. 서버가 Pixabay를 대신 부른다(API 키는 서버에만 있다).
 * Pixabay가 실패해도 에러를 내지 않고 "지금 검색할 수 없음"으로 답한다. 남의 장애가 우리 화면의 장애가 되지 않게 한다.
 */
@Service
public class StockPhotoService {

	private static final Logger log = LoggerFactory.getLogger(StockPhotoService.class);

	private final PixabayClient pixabay;

	StockPhotoService(PixabayClient pixabay) {
		this.pixabay = pixabay;
	}

	/** 검색어와 페이지가 범위 밖이면 400(VALIDATION_FAILED)이고 Pixabay를 부르지 않는다. */
	public SearchResult search(String rawQuery, int page) {
		SearchQuery query = SearchQuery.of(rawQuery, page);
		try {
			return SearchResult.of(pixabay.search(query));
		}
		catch (StockUnavailableException unavailable) {
			log.warn("소재 검색을 할 수 없음: {}", unavailable.getMessage());
			return SearchResult.unavailable();
		}
	}

}
