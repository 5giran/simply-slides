package com.simplyslides.stock;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.stock.PixabayClient.Found;

/**
 * 무료 소재 검색과, 고른 사진을 가져올 때 필요한 조회·내려받기. 서버가 Pixabay를 대신 부른다(API 키는 서버에만 있다).
 * 같은 검색(정규화한 검색어 + 페이지)과 같은 사진 조회는 24시간 동안 캐시에서 답하고 Pixabay를 부르지 않는다.
 * 캐시에 없는 같은 검색이 동시에 여럿 오면 Pixabay는 한 번만 부르고, 나머지 요청은 그 결과를 함께 받는다.
 * 검색은 Pixabay가 실패해도 에러를 내지 않고 "지금 검색할 수 없음"으로 답한다. 남의 장애가 우리 화면의 장애가 되지 않게 한다.
 * 가져오기는 사진 정보 없이는 진행할 수 없어서 503으로 알린다.
 */
@Service
public class StockPhotoService {

	private static final Logger log = LoggerFactory.getLogger(StockPhotoService.class);

	private final PixabayClient pixabay;

	private final StockCache cache;

	private final Duration retryAfter;

	// 같은 검색의 결과를 기다리는 시간의 상한. 먼저 부른 요청은 Pixabay 호출(app.stock.timeout 안에 끝난다)에
	// 캐시 읽기·쓰기를 더한 시간 안에 끝난다. 1초는 그 캐시 몫의 여유다(평소에는 몇 ms다).
	private final Duration waitLimit;

	// 지금 Pixabay에서 받아 오는 중인 검색. 값은 "곧 채워질 결과"다(CompletableFuture).
	// 같은 검색이 또 오면 Pixabay를 부르지 않고 이 결과가 채워지기를 기다린다. 받아 오는 동안에만 들어 있다.
	// 앱 한 대의 메모리에 있다. 앱이 여러 대면 대마다 한 번씩 부른다.
	private final ConcurrentHashMap<SearchQuery, CompletableFuture<SearchResult>> fetching = new ConcurrentHashMap<>();

	StockPhotoService(PixabayClient pixabay, StockCache cache, StockProperties properties) {
		this.pixabay = pixabay;
		this.cache = cache;
		this.retryAfter = properties.retryAfter();
		this.waitLimit = properties.timeout().plusSeconds(1);
	}

	/**
	 * 검색어와 페이지가 범위 밖이면 400(VALIDATION_FAILED)이고 Pixabay를 부르지 않는다.
	 * 캐시에 닿지 못해도 Pixabay를 부르지 않는다(StockCache). 실패한 검색은 캐시에 남기지 않는다.
	 * 캐시에 없는 같은 검색이 동시에 여럿 오면 먼저 온 요청 하나만 Pixabay를 부르고, 나머지는 그 결과를 기다린다.
	 * 그 호출이 실패하면 기다리던 요청도 "지금 검색할 수 없음"을 받는다(각자 다시 부르지 않는다).
	 */
	public SearchResult search(String rawQuery, int page) {
		SearchQuery query = SearchQuery.of(rawQuery, page);
		try {
			Optional<List<StockPhoto>> cached = cache.search(query);
			if (cached.isPresent()) {
				return SearchResult.of(cached.get());
			}
			// "이 검색은 내가 받아 온다"는 표시를 넣는다. 이미 있으면 넣지 않고, 먼저 넣은 요청의 것을 돌려받는다.
			// putIfAbsent는 넣기만 하고 바로 끝난다. computeIfAbsent의 람다 안에서 Pixabay를 부르면
			// 그 호출이 끝날 때까지 맵의 같은 칸에 든 다른 검색어도 함께 막힌다.
			CompletableFuture<SearchResult> mine = new CompletableFuture<>();
			CompletableFuture<SearchResult> first = fetching.putIfAbsent(query, mine);
			if (first != null) {
				return waitFor(first);
			}
			// 실패(예외)로 나가면 기다리는 요청들이 이 값을 받는다. 성공하면 받아 온 결과로 바뀐다.
			SearchResult result = SearchResult.unavailable();
			try {
				result = SearchResult.of(fetch(query));
				return result;
			}
			finally {
				// 성공, 실패, 예상하지 못한 예외의 모든 경우에 표시를 지우고 기다리는 요청을 깨운다.
				// 표시는 캐시에 쓴 뒤에(fetch 안) 지운다. 먼저 지우면 그 사이에 온 요청이 캐시에도 표시에도 없어서 또 부른다.
				fetching.remove(query, mine);
				mine.complete(result);
			}
		}
		catch (StockUnavailableException unavailable) {
			log.warn("소재 검색을 할 수 없음: {}", unavailable.getMessage());
			return SearchResult.unavailable();
		}
	}

	// 표시를 넣은 요청만 여기에 온다. 같은 검색은 한 번에 하나만 이 안에 있다.
	private List<StockPhoto> fetch(SearchQuery query) {
		// 캐시를 한 번 더 본다. 처음 캐시를 본 때와 표시를 넣은 때 사이에, 앞 요청이 캐시에 쓰고 표시를 지웠을 수 있다.
		Optional<List<StockPhoto>> cached = cache.search(query);
		if (cached.isPresent()) {
			return cached.get();
		}
		List<Found> found = askPixabay(() -> pixabay.search(query));
		List<StockPhoto> photos = found.stream().map(Found::photo).toList();
		cache.putSearch(query, photos);
		// 사진 정보도 함께 넣어 둔다. 검색 결과에서 고른 사진은 Pixabay를 다시 부르지 않고 가져온다.
		found.forEach(each -> cache.putPhoto(each.photo().id(), each.original()));
		return photos;
	}

	// 먼저 온 요청이 결과를 채울 때까지 이 요청의 스레드가 멈춰 기다린다. 끝없이 기다리지 않게 상한을 둔다.
	private SearchResult waitFor(CompletableFuture<SearchResult> first) {
		try {
			return first.get(waitLimit.toMillis(), TimeUnit.MILLISECONDS);
		}
		// 결과는 항상 값으로 채워서(complete) ExecutionException은 실제로 오지 않는다. get이 선언한 예외라 함께 잡는다.
		catch (TimeoutException | ExecutionException notInTime) {
			throw new StockUnavailableException("같은 검색의 결과를 " + waitLimit.toSeconds() + "초 안에 받지 못함");
		}
		catch (InterruptedException stopped) {
			// 앱을 내리는 중이다. 멈추라는 신호를 스레드에 다시 남기고 끝낸다.
			Thread.currentThread().interrupt();
			throw new StockUnavailableException("같은 검색의 결과를 기다리다 멈춤");
		}
	}

	/**
	 * 덱에 가져올 사진의 주소와 출처 표기. 클라이언트는 사진 ID만 보내고, 나머지는 서버가 Pixabay(또는 캐시)에서 받는다.
	 * 그래서 요청으로 출처를 꾸며 넣을 수 없고, 서버가 여는 주소도 Pixabay가 준 것뿐이다.
	 *
	 * @throws ApiException 없는 사진이면 404 NOT_FOUND. Pixabay에서 받을 수 없으면 503 STOCK_UNAVAILABLE과 Retry-After
	 */
	public StockOriginal find(long photoId) {
		try {
			Optional<StockOriginal> cached = cache.photo(photoId);
			if (cached.isPresent()) {
				return cached.get();
			}
			StockOriginal original = askPixabay(() -> pixabay.photo(photoId)).map(Found::original)
				.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Pixabay에서 사진을 찾을 수 없습니다."));
			cache.putPhoto(photoId, original);
			return original;
		}
		catch (StockUnavailableException unavailable) {
			log.warn("소재 사진 {}의 정보를 받을 수 없음: {}", photoId, unavailable.getMessage());
			throw new ApiException(ErrorCode.STOCK_UNAVAILABLE, "지금은 사진을 가져올 수 없습니다. 잠시 뒤 다시 시도해 주세요.",
					retryAfter(unavailable));
		}
	}

	/**
	 * 사진 파일을 내려받는다. 이미지 처리 스레드가 부른다(요청 스레드가 아니다).
	 * 이미지 서버가 4xx로 답하면 캐시에 둔 주소가 죽은 것이다. 그 사진의 캐시를 지워서 다시 가져올 때 새 주소를 받게 한다.
	 *
	 * @throws StockDownloadException 허용하지 않는 주소, 시간 초과, 크기 초과, 이미지 서버의 오류
	 */
	public byte[] download(long photoId, StockOriginal original) {
		try {
			return pixabay.download(original.downloadUrl());
		}
		catch (StockDownloadException failed) {
			if (failed.gone()) {
				cache.evictPhoto(photoId);
			}
			throw failed;
		}
	}

	// Pixabay가 한도가 열릴 시각을 알려 줬으면 그만큼(올림, 최소 1초), 아니면 설정값.
	private Duration retryAfter(StockUnavailableException unavailable) {
		Duration known = unavailable.retryAfter();
		return known == null ? retryAfter : Duration.ofSeconds(Math.max(1, (known.toMillis() + 999) / 1000));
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
