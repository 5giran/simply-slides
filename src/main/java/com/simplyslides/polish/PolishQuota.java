package com.simplyslides.polish;

import java.time.LocalDate;

import org.springframework.stereotype.Component;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.llm.LlmDailyQuota;
import com.simplyslides.llm.LlmDailyQuota.Bucket;
import com.simplyslides.llm.LlmDailyQuota.Counted;
import com.simplyslides.llm.LlmProperties;

/**
 * 글 다듬기의 하루 횟수. 세는 일은 LlmDailyQuota가 한다(메모 초안과 같은 방법이다).
 * 통은 메모 초안과 따로다. 다듬기는 한 번이 싸고 덱 하나에서 여러 번 쓴다. 같은 통이면 다듬기 몇 번에 초안을 만들 횟수가 없어진다.
 * Redis에 닿지 못해 세지 못하면 통과시키지 않고 막는다(503). 횟수가 비용의 상한이라서 세지 못하면 상한이 없는 것과 같다.
 */
@Component
class PolishQuota {

	// Redis 키의 앞부분. 키는 polish:ip:{날짜}:{IP}, polish:all:{날짜}다.
	private static final String BUCKET = "polish";

	private final LlmDailyQuota quota;

	private final Bucket bucket;

	private final LlmProperties limits;

	PolishQuota(LlmDailyQuota quota, PolishProperties properties, LlmProperties limits) {
		this.quota = quota;
		this.bucket = new Bucket(BUCKET, properties.dailyLimitPerIp(), properties.dailyLimitTotal());
		this.limits = limits;
	}

	/**
	 * 이 요청을 오늘의 한 번으로 센다. IP의 한도를 넘었으면 429(RATE_LIMITED), 서비스 전체의 한도를 넘었으면 503(POLISH_DAILY_LIMIT),
	 * 세지 못했으면 503(POLISH_UNAVAILABLE)을 던진다. 던진 경우에는 아무것도 세지 않았다.
	 */
	void count(String remoteAddr) {
		Counted counted = quota.count(bucket, remoteAddr);
		switch (counted.outcome()) {
			case COUNTED -> {
			}
			case IP_LIMIT -> throw new ApiException(ErrorCode.RATE_LIMITED,
					"오늘 글 다듬기를 쓸 수 있는 횟수를 모두 썼습니다. 내일 다시 쓸 수 있습니다.", counted.untilTomorrow());
			case TOTAL_LIMIT -> throw new ApiException(ErrorCode.POLISH_DAILY_LIMIT,
					"오늘은 글 다듬기가 마감되었습니다. 내일 다시 쓸 수 있습니다.", counted.untilTomorrow());
			case UNCOUNTABLE -> throw new ApiException(ErrorCode.POLISH_UNAVAILABLE,
					"지금은 글 다듬기를 쓸 수 없습니다. 잠시 뒤에 다시 시도해 주세요.", limits.retryAfter());
		}
	}

	static String totalKey(LocalDate day) {
		return LlmDailyQuota.totalKey(BUCKET, day);
	}

}
