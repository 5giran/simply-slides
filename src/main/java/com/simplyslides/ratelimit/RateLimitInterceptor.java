package com.simplyslides.ratelimit;

import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 컨트롤러 메서드가 불리기 직전에, @RateLimited가 붙은 요청의 횟수를 센다.
 * Security 필터 뒤에서 돈다. 편집 토큰이 틀린 요청은 여기까지 오지 않고 401로 끝나므로 세지 않는다.
 * 본문 검사(400)보다는 먼저 돈다. 틀린 요청도 한 번으로 센다.
 * 누구인지는 request.getRemoteAddr()로 읽는다. 운영에서는 nginx가 넘겨준 실제 클라이언트 IP다(docs/decisions/infra.md "요청은 Cloudflare를 거쳐야만 닿는다").
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

	private final RateLimiter rateLimiter;

	RateLimitInterceptor(RateLimiter rateLimiter) {
		this.rateLimiter = rateLimiter;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		if (handler instanceof HandlerMethod method) {
			RateLimited limited = method.getMethodAnnotation(RateLimited.class);
			if (limited != null) {
				// 넘었으면 ApiException이 나가고, 다른 에러와 같은 길(GlobalExceptionHandler)로 429 응답이 된다.
				rateLimiter.check(limited.value(), request.getRemoteAddr());
			}
		}
		return true;
	}

}
