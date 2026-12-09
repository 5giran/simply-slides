package com.simplyslides.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

/**
 * IP별 요청 횟수 제한. Redis의 고정 구간 카운터다(docs/spec.md "어뷰징 방어").
 * 시간을 구간(기본 1분)으로 자르고, "대상 + 누구 + 몇 번째 구간"을 키로 요청마다 1씩 올린다. 한도를 넘으면 429다.
 * 구간이 바뀌면 키가 바뀌므로 횟수는 0부터 다시 센다. 지난 구간의 키는 만료 시간이 지나면 Redis가 지운다.
 * - 고정 구간의 한계: 구간 끝과 다음 구간 처음에 몰아서 보내면 잠깐 한도의 두 배까지 통과한다.
 *   여기서 막으려는 것은 계속되는 과한 사용이라 받아들였다. 정확히 막으려면 요청 시각을 모두 기억해야 한다.
 * - 앱이 여러 대여도 같은 Redis를 보면 횟수가 합쳐진다. 앱 메모리에 세면 서버마다 따로 센다.
 */
@Component
public class RateLimiter {

	private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

	// 올리기(INCR)와 만료 시간 걸기(PEXPIRE)를 Redis 안에서 한 번에 한다(Lua 스크립트는 중간에 다른 명령이 끼지 않는다).
	// 두 명령을 따로 보내면, 올린 직후 앱이 죽었을 때 만료 시간 없는 키가 남는다.
	// 동시에 온 요청도 Redis가 하나씩 올리므로 한도를 넘겨 통과하는 요청이 없다.
	private static final RedisScript<Long> INCREMENT = new DefaultRedisScript<>("""
			local count = redis.call('INCR', KEYS[1])
			if count == 1 then
				redis.call('PEXPIRE', KEYS[1], ARGV[1])
			end
			return count
			""", Long.class);

	private final StringRedisTemplate redis;

	private final RateLimitProperties properties;

	private final Clock clock;

	RateLimiter(StringRedisTemplate redis, RateLimitProperties properties, Clock clock) {
		this.redis = redis;
		this.properties = properties;
		this.clock = clock;
	}

	/** 이 요청을 한 번으로 센다. 이번 구간의 한도를 넘었으면 429(RATE_LIMITED)를 던진다. */
	public void check(RateLimitTarget target, String remoteAddr) {
		long windowMillis = properties.window().toMillis();
		long now = clock.millis();
		Long count;
		try {
			count = redis.execute(INCREMENT, List.of(key(target, remoteAddr, now / windowMillis)), Long.toString(windowMillis));
		}
		catch (RuntimeException redisDown) {
			// Redis에 닿지 못하면 세지 않고 통과시킨다. 횟수 제한은 보조 방어라서, Redis 장애가 서비스 전체 장애가 되는 쪽이 더 나쁘다.
			// 그동안에도 대기열 상한(이미지, PDF)과 덱당 상한은 그대로 서버를 지킨다.
			log.warn("요청 횟수를 세지 못해 제한 없이 통과시킴({}): {}", target, redisDown.toString());
			return;
		}
		if (count != null && count > properties.limitOf(target)) {
			// 이번 구간이 끝날 때까지 남은 시간. 올림해서 최소 1초다(0초면 바로 다시 보내 또 막힌다).
			long remainingMillis = windowMillis - now % windowMillis;
			throw new ApiException(ErrorCode.RATE_LIMITED, "요청이 너무 많습니다. 잠시 뒤에 다시 시도해 주세요.",
					Duration.ofSeconds((remainingMillis + 999) / 1000));
		}
	}

	static String key(RateLimitTarget target, String remoteAddr, long windowIndex) {
		return "rate:" + target.name().toLowerCase() + ":" + ClientKey.of(remoteAddr) + ":" + windowIndex;
	}

}
