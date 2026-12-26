package com.simplyslides.llm;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import com.simplyslides.ratelimit.ClientKey;

/**
 * LLM을 부르는 기능의 하루 횟수. LLM은 부를 때마다 돈이 들어서, IP 하나와 서비스 전체가 하루에 부를 수 있는 횟수를 정해 둔다.
 * 세는 방법은 기능이 달라도 같고, 통(Bucket)은 기능마다 따로다. 한 기능의 횟수가 다른 기능의 횟수를 줄이지 않는다.
 * Redis에 "통 + 날짜 + 누구"를 키로 센다. 날짜가 바뀌면 키가 바뀌어 0부터 다시 센다.
 * 1분 단위 요청 횟수 제한(RateLimiter)과 다른 점:
 * - 한도를 넘은 요청은 세지 않는다. 센 수가 곧 LLM까지 간 요청 수다. IP 한도에 걸린 요청이 전체 횟수를 깎지 않는다.
 * - Redis에 닿지 못하면 통과시키지 않는다(UNCOUNTABLE). RateLimiter는 통과시킨다. 저쪽은 서버를 지키는 보조 방어이고,
 *   이쪽은 비용의 상한이라서 세지 못하면 상한이 없는 것과 같다.
 * 어떤 에러 코드와 문장으로 답할지는 부른 기능이 정한다.
 */
@Component
public class LlmDailyQuota {

	private static final Logger log = LoggerFactory.getLogger(LlmDailyQuota.class);

	/**
	 * 기능 하나의 통.
	 *
	 * @param name Redis 키의 앞부분(예: draft). 기능마다 달라야 한다
	 * @param perIpLimit IP 하나가 하루에 쓸 수 있는 횟수
	 * @param totalLimit 서비스 전체가 하루에 쓸 수 있는 횟수
	 */
	public record Bucket(String name, int perIpLimit, int totalLimit) {
	}

	public enum Outcome {

		/** 오늘의 한 번으로 셌다. LLM을 불러도 된다. */
		COUNTED,
		/** 이 IP가 오늘 횟수를 다 썼다. 세지 않았다. */
		IP_LIMIT,
		/** 서비스 전체가 오늘 횟수를 다 썼다. 세지 않았다. */
		TOTAL_LIMIT,
		/** Redis에 닿지 못해 세지 못했다. */
		UNCOUNTABLE

	}

	/**
	 * @param outcome 센 결과
	 * @param untilTomorrow 내일 0시까지 남은 시간(한도에 걸렸을 때 Retry-After로 쓴다)
	 */
	public record Counted(Outcome outcome, Duration untilTomorrow) {
	}

	// 날짜가 지난 키를 Redis가 지우기까지의 시간. 하루보다 길기만 하면 된다.
	private static final Duration KEY_TTL = Duration.ofDays(2);

	private static final long IP_LIMIT = 1;

	private static final long TOTAL_LIMIT = 2;

	// 두 횟수를 보고 올리는 일을 Redis 안에서 한 번에 한다(Lua 스크립트는 중간에 다른 명령이 끼지 않는다).
	// 따로 하면 동시에 온 요청들이 모두 "아직 한도 전"을 보고 함께 통과한다.
	// KEYS: IP의 키, 전체의 키. ARGV: IP 한도, 전체 한도, 키의 만료 시간(초).
	private static final RedisScript<Long> COUNT = new DefaultRedisScript<>("""
			if tonumber(redis.call('GET', KEYS[1]) or '0') >= tonumber(ARGV[1]) then
				return 1
			end
			if tonumber(redis.call('GET', KEYS[2]) or '0') >= tonumber(ARGV[2]) then
				return 2
			end
			redis.call('INCR', KEYS[1])
			redis.call('EXPIRE', KEYS[1], ARGV[3])
			redis.call('INCR', KEYS[2])
			redis.call('EXPIRE', KEYS[2], ARGV[3])
			return 0
			""", Long.class);

	private final StringRedisTemplate redis;

	private final LlmProperties properties;

	private final Clock clock;

	LlmDailyQuota(StringRedisTemplate redis, LlmProperties properties, Clock clock) {
		this.redis = redis;
		this.properties = properties;
		this.clock = clock;
	}

	/** 이 요청을 이 통의 오늘 한 번으로 센다. COUNTED가 아니면 아무것도 세지 않았다. */
	public Counted count(Bucket bucket, String remoteAddr) {
		ZonedDateTime now = clock.instant().atZone(properties.dayZone());
		LocalDate today = now.toLocalDate();
		Duration untilTomorrow = Duration.between(now, today.plusDays(1).atStartOfDay(properties.dayZone()));
		Long result;
		try {
			result = redis.execute(COUNT, List.of(ipKey(bucket.name(), today, remoteAddr), totalKey(bucket.name(), today)),
					Integer.toString(bucket.perIpLimit()), Integer.toString(bucket.totalLimit()),
					Long.toString(KEY_TTL.toSeconds()));
		}
		catch (RuntimeException redisDown) {
			log.warn("하루 횟수({})를 세지 못해 요청을 막음: {}", bucket.name(), redisDown.getClass().getSimpleName());
			return new Counted(Outcome.UNCOUNTABLE, untilTomorrow);
		}
		if (result != null && result == IP_LIMIT) {
			return new Counted(Outcome.IP_LIMIT, untilTomorrow);
		}
		if (result != null && result == TOTAL_LIMIT) {
			log.warn("서비스 전체 하루 횟수({}, {}번)를 모두 씀", bucket.name(), bucket.totalLimit());
			return new Counted(Outcome.TOTAL_LIMIT, untilTomorrow);
		}
		return new Counted(Outcome.COUNTED, untilTomorrow);
	}

	public static String ipKey(String bucketName, LocalDate day, String remoteAddr) {
		return bucketName + ":ip:" + day + ":" + ClientKey.of(remoteAddr);
	}

	public static String totalKey(String bucketName, LocalDate day) {
		return bucketName + ":all:" + day;
	}

	/** 이 시각이 속한 날짜(하루가 바뀌는 시간대 기준). */
	public static LocalDate day(Clock clock, ZoneId dayZone) {
		return clock.instant().atZone(dayZone).toLocalDate();
	}

}
