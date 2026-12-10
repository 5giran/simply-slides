package com.simplyslides.ratelimit;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * IP별 요청 횟수 제한의 숫자. 기본값은 application.properties에 있다.
 *
 * @param window 횟수를 세는 구간의 길이
 * @param limits 대상별로 한 구간에 허용하는 횟수
 */
@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(Duration window, Map<RateLimitTarget, Integer> limits) {

	public RateLimitProperties {
		limits = limits == null ? Map.of() : Map.copyOf(limits);
		// 대상을 더하고 횟수를 적지 않으면 그 대상은 제한 없이 열린다. 그런 상태로는 뜨지 않게 한다.
		List<RateLimitTarget> missing = Arrays.stream(RateLimitTarget.values()).filter(Predicate.not(limits::containsKey)).toList();
		if (!missing.isEmpty()) {
			throw new IllegalStateException("app.rate-limit.limits에 횟수가 없는 대상: " + missing);
		}
	}

	int limitOf(RateLimitTarget target) {
		return limits.get(target);
	}

}
