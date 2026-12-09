package com.simplyslides.image;

import java.time.Duration;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 같은 덱에 같은 사진을 다시 올리면 새 덱 이미지 행은 지우고 먼저 있던 행을 쓴다.
 * 화면은 지워진 새 ID로 상태를 묻고 있으므로 "새 ID → 먼저 있던 ID"를 잠시 기억해 둔다(Redis).
 * 화면이 처리 결과를 기다리는 몇 초~몇 분만 필요한 값이라 DB 컬럼을 늘리지 않았다. 값이 사라지면 그 ID 조회는 404다.
 */
@Component
class MergedImages {

	private final StringRedisTemplate redis;

	private final Duration ttl;

	MergedImages(StringRedisTemplate redis, ImageProperties properties) {
		this.redis = redis;
		this.ttl = properties.mergedIdTtl();
	}

	void remember(long mergedId, long existingId) {
		redis.opsForValue().set(key(mergedId), Long.toString(existingId), ttl);
	}

	Optional<Long> existingId(long mergedId) {
		return Optional.ofNullable(redis.opsForValue().get(key(mergedId))).map(Long::valueOf);
	}

	private static String key(long mergedId) {
		return "image:merged:" + mergedId;
	}

}
