package com.simplyslides.draft;

import java.time.LocalDate;

import org.springframework.stereotype.Component;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.llm.LlmDailyQuota;
import com.simplyslides.llm.LlmDailyQuota.Bucket;
import com.simplyslides.llm.LlmDailyQuota.Counted;
import com.simplyslides.llm.LlmProperties;

/**
 * 메모 초안의 하루 횟수. 세는 일은 LlmDailyQuota가 한다(LLM을 부르는 기능이 함께 쓴다. 통은 기능마다 따로다).
 * 여기서 정하는 것은 초안의 통(이름과 한도)과, 한도에 걸렸을 때 초안의 어떤 에러로 답하는가다.
 * Redis에 닿지 못해 세지 못하면 통과시키지 않고 막는다(503). 횟수가 비용의 상한이라서 세지 못하면 상한이 없는 것과 같다.
 * 막히는 것은 메모 초안 하나뿐이고 나머지 기능은 그대로다.
 */
@Component
class DraftQuota {

	// Redis 키의 앞부분. 키는 draft:ip:{날짜}:{IP}, draft:all:{날짜}다.
	private static final String BUCKET = "draft";

	private final LlmDailyQuota quota;

	private final Bucket bucket;

	private final LlmProperties limits;

	DraftQuota(LlmDailyQuota quota, DraftProperties properties, LlmProperties limits) {
		this.quota = quota;
		this.bucket = new Bucket(BUCKET, properties.dailyLimitPerIp(), properties.dailyLimitTotal());
		this.limits = limits;
	}

	/**
	 * 이 요청을 오늘의 한 번으로 센다. IP의 한도를 넘었으면 429(RATE_LIMITED), 서비스 전체의 한도를 넘었으면 503(DRAFT_DAILY_LIMIT),
	 * 세지 못했으면 503(DRAFT_UNAVAILABLE)을 던진다. 던진 경우에는 아무것도 세지 않았다.
	 */
	void count(String remoteAddr) {
		Counted counted = quota.count(bucket, remoteAddr);
		switch (counted.outcome()) {
			case COUNTED -> {
			}
			case IP_LIMIT -> throw new ApiException(ErrorCode.RATE_LIMITED,
					"오늘 메모로 시작하기를 쓸 수 있는 횟수를 모두 썼습니다. 내일 다시 쓸 수 있습니다.", counted.untilTomorrow());
			case TOTAL_LIMIT -> throw new ApiException(ErrorCode.DRAFT_DAILY_LIMIT,
					"오늘은 메모로 시작하기가 마감되었습니다. 내일 다시 쓸 수 있습니다.", counted.untilTomorrow());
			case UNCOUNTABLE -> throw new ApiException(ErrorCode.DRAFT_UNAVAILABLE,
					"지금은 메모로 시작하기를 쓸 수 없습니다. 잠시 뒤에 다시 시도해 주세요.", limits.retryAfter());
		}
	}

	static String totalKey(LocalDate day) {
		return LlmDailyQuota.totalKey(BUCKET, day);
	}

}
