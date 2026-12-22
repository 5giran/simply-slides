package com.simplyslides.draft;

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

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.ratelimit.ClientKey;

/**
 * 메모 초안의 하루 횟수. LLM은 부를 때마다 돈이 들어서, IP 하나와 서비스 전체가 하루에 부를 수 있는 횟수를 정해 둔다.
 * Redis에 "날짜 + 누구"를 키로 센다. 날짜가 바뀌면 키가 바뀌어 0부터 다시 센다.
 * 1분 단위 요청 횟수 제한(RateLimiter)과 다른 점:
 * - 한도를 넘은 요청은 세지 않는다. 센 수가 곧 LLM까지 간 요청 수다. IP 한도에 걸린 요청이 전체 횟수를 깎지 않는다.
 * - Redis에 닿지 못하면 통과시키지 않고 막는다(503). RateLimiter는 통과시킨다. 저쪽은 서버를 지키는 보조 방어이고,
 *   이쪽은 비용의 상한이라서 세지 못하면 상한이 없는 것과 같다. 막히는 것은 메모 초안 하나뿐이고 나머지 기능은 그대로다.
 */
@Component
class DraftQuota {

	private static final Logger log = LoggerFactory.getLogger(DraftQuota.class);

	// 날짜가 지난 키를 Redis가 지우기까지의 시간. 하루보다 길기만 하면 된다.
	private static final Duration KEY_TTL = Duration.ofDays(2);

	private static final long OK = 0;

	private static final long IP_LIMIT = 1;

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

	private final DraftProperties properties;

	private final Clock clock;

	DraftQuota(StringRedisTemplate redis, DraftProperties properties, Clock clock) {
		this.redis = redis;
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * 이 요청을 오늘의 한 번으로 센다. IP의 한도를 넘었으면 429(RATE_LIMITED), 서비스 전체의 한도를 넘었으면 503(DRAFT_DAILY_LIMIT),
	 * 세지 못했으면 503(DRAFT_UNAVAILABLE)을 던진다. 던진 경우에는 아무것도 세지 않았다.
	 */
	void count(String remoteAddr) {
		ZonedDateTime now = clock.instant().atZone(properties.dayZone());
		LocalDate today = now.toLocalDate();
		Long result;
		try {
			result = redis.execute(COUNT, List.of(ipKey(today, remoteAddr), totalKey(today)),
					Integer.toString(properties.dailyLimitPerIp()), Integer.toString(properties.dailyLimitTotal()),
					Long.toString(KEY_TTL.toSeconds()));
		}
		catch (RuntimeException redisDown) {
			log.warn("메모 초안의 하루 횟수를 세지 못해 요청을 막음: {}", redisDown.getClass().getSimpleName());
			throw new ApiException(ErrorCode.DRAFT_UNAVAILABLE, "지금은 메모로 시작하기를 쓸 수 없습니다. 잠시 뒤에 다시 시도해 주세요.",
					properties.retryAfter());
		}
		if (result == null || result == OK) {
			return;
		}
		// 내일 0시까지 남은 시간
		Duration untilTomorrow = Duration.between(now, today.plusDays(1).atStartOfDay(properties.dayZone()));
		if (result == IP_LIMIT) {
			throw new ApiException(ErrorCode.RATE_LIMITED, "오늘 메모로 시작하기를 쓸 수 있는 횟수를 모두 썼습니다. 내일 다시 쓸 수 있습니다.",
					untilTomorrow);
		}
		log.warn("메모 초안의 서비스 전체 하루 횟수({}번)를 모두 씀", properties.dailyLimitTotal());
		throw new ApiException(ErrorCode.DRAFT_DAILY_LIMIT, "오늘은 메모로 시작하기가 마감되었습니다. 내일 다시 쓸 수 있습니다.",
				untilTomorrow);
	}

	static String ipKey(LocalDate day, String remoteAddr) {
		return "draft:ip:" + day + ":" + ClientKey.of(remoteAddr);
	}

	static String totalKey(LocalDate day) {
		return "draft:all:" + day;
	}

	/** 이 시각이 속한 날짜(하루가 바뀌는 시간대 기준). */
	static LocalDate day(Clock clock, ZoneId dayZone) {
		return clock.instant().atZone(dayZone).toLocalDate();
	}

}
