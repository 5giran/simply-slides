package com.simplyslides.ratelimit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 이 요청은 IP별 횟수 제한을 받는다. 컨트롤러 메서드에 붙인다. 넘으면 429 RATE_LIMITED와 Retry-After다.
 * 제한 대상인지가 엔드포인트 바로 위에 보이게 하려고 경로 목록 대신 표시를 쓴다. 세는 일은 RateLimitInterceptor가 한다.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimited {

	RateLimitTarget value();

}
