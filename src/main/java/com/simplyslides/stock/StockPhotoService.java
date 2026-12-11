package com.simplyslides.stock;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 무료 소재 검색. 서버가 Pixabay를 대신 부른다(API 키는 서버에만 있다).
 * 같은 검색(정규화한 검색어 + 페이지)은 24시간 동안 캐시에서 답하고 Pixabay를 부르지 않는다.
 * Pixabay가 실패해도 에러를 내지 않고 "지금 검색할 수 없음"으로 답한다. 남의 장애가 우리 화면의 장애가 되지 않게 한다.
 */
@Service
public class StockPhotoService {

	private static final Logger log = LoggerFactory.getLogger(StockPhotoService.class);

	private final PixabayClient pixabay;

	private final StockCache cache;

	StockPhotoService(PixabayClient pixabay, StockCache cache) {
		this.pixabay = pixabay;
		this.cache = cache;
	}

	/**
	 * 검색어와 페이지가 범위 밖이면 400(VALIDATION_FAILED)이고 Pixabay를 부르지 않는다.
	 * 캐시에 닿지 못해도 Pixabay를 부르지 않는다(StockCache). 실패한 검색은 캐시에 남기지 않는다.
	 * 같은 검색이 동시에 여럿 오면 각자 Pixabay를 부른다(합치지 않는다. 확장 과제다).
	 */
	public SearchResult search(String rawQuery, int page) {
		SearchQuery query = SearchQuery.of(rawQuery, page);
		try {
			Optional<List<StockPhoto>> cached = cache.search(query);
			if (cached.isPresent()) {
				return SearchResult.of(cached.get());
			}
			List<StockPhoto> photos = askPixabay(() -> pixabay.search(query));
			cache.putSearch(query, photos);
			return SearchResult.of(photos);
		}
		catch (StockUnavailableException unavailable) {
			log.warn("소재 검색을 할 수 없음: {}", unavailable.getMessage());
			return SearchResult.unavailable();
		}
	}

	/**
	 * Pixabay를 부르는 모든 길이 여기를 지난다.
	 * Pixabay가 한도 초과(429)를 알리면 그 시간만큼 쉰다는 표시를 남기고, 쉬는 동안에는 부르지 않는다.
	 * IP별 요청 횟수 제한은 한 사람이 과하게 쓰는 것을 막을 뿐, 여러 사람의 합이 키 하나의 한도(1분 100회)를 넘는 것은 막지 못한다.
	 * 넘긴 뒤에도 계속 부르면 넘긴 상태가 이어진다.
	 */
	private <T> T askPixabay(Supplier<T> call) {
		cache.paused().ifPresent(remaining -> {
			throw new StockUnavailableException("Pixabay 한도 초과 뒤 쉬는 중", remaining);
		});
		try {
			return call.get();
		}
		catch (StockUnavailableException unavailable) {
			if (unavailable.retryAfter() != null) {
				cache.pause(unavailable.retryAfter());
			}
			throw unavailable;
		}
	}

}
