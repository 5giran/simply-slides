package com.simplyslides.stock;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pixabay에서 받은 것을 Redis에 24시간 둔다. 속도만을 위한 것이 아니다.
 * Pixabay 약관이 요청 결과를 24시간 캐시하라고 요구하고, 한도가 API 키 하나에 1분 100회라서
 * 같은 검색을 다시 Pixabay로 보내지 않는 것이 한도 안에서 버티는 방법이다.
 * - 두 가지를 따로 담는다: 검색 결과(검색어 + 페이지 → 사진 목록), 사진 정보(사진 ID → 내려받을 주소와 출처 표기).
 * - 담는 것은 Pixabay 응답 원문이 아니라 우리가 쓰는 칸뿐이다(API 키 없음).
 * - 결과가 0장인 검색도 담는다. 실패는 담지 않는다(담으면 Pixabay가 살아난 뒤에도 24시간 동안 "안 됨"이다).
 * - 읽기에 실패하면(Redis에 닿지 못함) "캐시에 없음"으로 넘기지 않고 예외를 던진다.
 *   캐시 없이 요청마다 Pixabay를 부르면 한도가 금방 바닥나기 때문이다(docs/decisions/stock.md "무료 소재 검색: 남의 서버를 부르는 일에 상한을 둔다").
 * - "Pixabay가 한도 초과를 알렸으니 잠시 부르지 않는다"는 표시도 여기에 둔다.
 */
@Component
class StockCache {

	private static final Logger log = LoggerFactory.getLogger(StockCache.class);

	// 캐시에 담는 것은 글자와 숫자뿐이라 기본 설정의 변환기 하나면 된다. 스레드에 안전해서 함께 쓴다.
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final TypeReference<List<StockPhoto>> PHOTO_LIST = new TypeReference<>() {
	};

	static final String PAUSED_KEY = "stock:paused";

	// 쉬는 시간의 범위. Pixabay의 한도 구간이 60초라서 헤더가 이상한 값을 줘도 그보다 오래 쉬지 않는다.
	private static final Duration MIN_PAUSE = Duration.ofSeconds(1);

	private static final Duration MAX_PAUSE = Duration.ofSeconds(60);

	private final StringRedisTemplate redis;

	private final Duration ttl;

	StockCache(StringRedisTemplate redis, StockProperties properties) {
		this.redis = redis;
		this.ttl = properties.cacheTtl();
	}

	/**
	 * 캐시에 든 검색 결과. 없으면 비어 있다.
	 *
	 * @throws StockUnavailableException Redis에 닿지 못함
	 */
	Optional<List<StockPhoto>> search(SearchQuery query) {
		String json = read(searchKey(query));
		if (json == null) {
			return Optional.empty();
		}
		try {
			return Optional.of(JSON.readValue(json, PHOTO_LIST));
		}
		catch (JacksonException unreadable) {
			// 배포로 칸이 바뀌어 예전 값을 읽지 못하는 경우다. 없는 것으로 보고 새로 받아 덮어쓴다.
			return Optional.empty();
		}
	}

	/** 쓰기에 실패해도 이번 응답은 나간다(이미 받은 결과다). 다음 요청은 읽기에서 실패해 Pixabay를 부르지 않는다. */
	void putSearch(SearchQuery query, List<StockPhoto> photos) {
		write(searchKey(query), JSON.writeValueAsString(photos));
	}

	/**
	 * 캐시에 든 사진 정보(내려받을 주소와 출처 표기). 없으면 비어 있다.
	 *
	 * @throws StockUnavailableException Redis에 닿지 못함
	 */
	Optional<StockOriginal> photo(long photoId) {
		String json = read(photoKey(photoId));
		if (json == null) {
			return Optional.empty();
		}
		try {
			return Optional.of(JSON.readValue(json, StockOriginal.class));
		}
		catch (JacksonException unreadable) {
			return Optional.empty();
		}
	}

	void putPhoto(long photoId, StockOriginal original) {
		write(photoKey(photoId), JSON.writeValueAsString(original));
	}

	/** 캐시에 둔 주소가 죽었다(내려받기가 4xx). 지워서 다음 가져오기가 새 주소를 받게 한다. */
	void evictPhoto(long photoId) {
		try {
			redis.delete(photoKey(photoId));
		}
		catch (RuntimeException redisDown) {
			log.warn("소재 캐시에서 지우지 못함: {}", redisDown.toString());
		}
	}

	/**
	 * Pixabay가 한도 초과(429)를 알렸다. 한도가 다시 열릴 때까지 Pixabay를 부르지 않도록 표시해 둔다.
	 * 표시는 스스로 사라진다(TTL). 앱이 여러 대여도 같은 Redis를 보면 함께 쉰다.
	 */
	void pause(Duration duration) {
		Duration bounded = duration.compareTo(MIN_PAUSE) < 0 ? MIN_PAUSE
				: duration.compareTo(MAX_PAUSE) > 0 ? MAX_PAUSE : duration;
		try {
			redis.opsForValue().set(PAUSED_KEY, "1", bounded);
		}
		catch (RuntimeException redisDown) {
			log.warn("Pixabay 쉬는 표시를 쓰지 못함: {}", redisDown.toString());
		}
	}

	/**
	 * 쉬는 중이면 남은 시간. 아니면 비어 있다.
	 *
	 * @throws StockUnavailableException Redis에 닿지 못함
	 */
	Optional<Duration> paused() {
		try {
			// 키가 없으면 -2, 만료 시간이 없으면 -1이 온다. 둘 다 쉬는 중이 아니다.
			Long millis = redis.getExpire(PAUSED_KEY, TimeUnit.MILLISECONDS);
			return millis != null && millis > 0 ? Optional.of(Duration.ofMillis(millis)) : Optional.empty();
		}
		catch (RuntimeException redisDown) {
			throw new StockUnavailableException("캐시(Redis)에 닿지 못함: " + redisDown.getClass().getSimpleName());
		}
	}

	private String read(String key) {
		try {
			return redis.opsForValue().get(key);
		}
		catch (RuntimeException redisDown) {
			throw new StockUnavailableException("캐시(Redis)에 닿지 못함: " + redisDown.getClass().getSimpleName());
		}
	}

	private void write(String key, String value) {
		try {
			redis.opsForValue().set(key, value, ttl);
		}
		catch (RuntimeException redisDown) {
			log.warn("소재 캐시에 쓰지 못함: {}", redisDown.toString());
		}
	}

	static String photoKey(long photoId) {
		return "stock:photo:" + photoId;
	}

	// 페이지를 앞에 둔다. 검색어에는 어떤 글자든 올 수 있어서, 뒤에 두면 "cat:2"라는 검색어와 구분되지 않는다.
	static String searchKey(SearchQuery query) {
		return "stock:search:" + query.page() + ":" + query.text();
	}

}
