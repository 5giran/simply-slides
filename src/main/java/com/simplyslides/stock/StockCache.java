package com.simplyslides.stock;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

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
 * - 담는 것은 Pixabay 응답 원문이 아니라 우리가 내려 주는 목록이다(필요한 칸만, API 키 없음).
 * - 결과가 0장인 검색도 담는다. 실패는 담지 않는다(담으면 Pixabay가 살아난 뒤에도 24시간 동안 "안 됨"이다).
 * - 읽기에 실패하면(Redis에 닿지 못함) "캐시에 없음"으로 넘기지 않고 예외를 던진다.
 *   캐시 없이 요청마다 Pixabay를 부르면 한도가 금방 바닥나기 때문이다(README "무료 소재: 캐시가 한도를 지킨다").
 */
@Component
class StockCache {

	private static final Logger log = LoggerFactory.getLogger(StockCache.class);

	// 캐시에 담는 것은 글자와 숫자뿐이라 기본 설정의 변환기 하나면 된다. 스레드에 안전해서 함께 쓴다.
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final TypeReference<List<StockPhoto>> PHOTO_LIST = new TypeReference<>() {
	};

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

	// 페이지를 앞에 둔다. 검색어에는 어떤 글자든 올 수 있어서, 뒤에 두면 "cat:2"라는 검색어와 구분되지 않는다.
	static String searchKey(SearchQuery query) {
		return "stock:search:" + query.page() + ":" + query.text();
	}

}
