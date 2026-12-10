package com.simplyslides.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.simplyslides.ratelimit.RateLimitInterceptor;

/**
 * 화면 경로(docs/api.md "화면 경로") → 정적 HTML 파일.
 * 화면은 서버 템플릿 없이 정적 파일(src/main/resources/static)과 REST API만 쓴다.
 * 여기서는 확장자 없는 화면 주소를 그 파일로 넘겨(forward) 줄 뿐이다. 홈(/)은 Spring Boot가 index.html로 넘긴다.
 */
@Configuration(proxyBeanMethods = false)
public class WebConfig implements WebMvcConfigurer {

	private final RateLimitInterceptor rateLimitInterceptor;

	WebConfig(RateLimitInterceptor rateLimitInterceptor) {
		this.rateLimitInterceptor = rateLimitInterceptor;
	}

	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		// IP별 요청 횟수 제한. 실제로 세는 것은 @RateLimited가 붙은 API뿐이다.
		registry.addInterceptor(rateLimitInterceptor).addPathPatterns("/api/**");
	}

	@Override
	public void addViewControllers(ViewControllerRegistry registry) {
		// 편집 토큰은 주소의 # 뒤에 있어서 서버로 오지 않는다. 서버가 보는 경로는 언제나 /e 다.
		registry.addViewController("/e").setViewName("forward:/edit.html");
		// 공유 토큰은 읽기만 허용하므로 경로에 둔다. 토큰이 맞는지는 화면이 부르는 GET /api/p/{shareToken}이 판단한다.
		registry.addViewController("/p/{shareToken}").setViewName("forward:/share.html");
		// PDF 인쇄용 화면. 렌더링 토큰도 # 뒤에 있다. PDF를 만드는 크롬만 내부망 주소로 연다(바깥에서 오는 요청은 nginx가 막는다).
		registry.addViewController("/print").setViewName("forward:/print.html");
	}

}
