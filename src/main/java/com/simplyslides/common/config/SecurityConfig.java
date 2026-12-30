package com.simplyslides.common.config;

import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.web.servlet.HandlerExceptionResolver;

import com.simplyslides.auth.EditTokenAuthenticationFilter;
import com.simplyslides.auth.ProblemAuthenticationEntryPoint;
import com.simplyslides.deck.DeckRepository;
import com.simplyslides.deck.DeckUsageRecorder;

/**
 * 요청이 컨트롤러에 닿기 전에 지나가는 Security 필터 묶음.
 * 편집 API(/api/deck 아래)와 소재 검색(/api/stock-photos)만 편집 토큰을 요구하고 나머지는 허용한다.
 * 모든 응답에 보안 헤더(Referrer-Policy, Content-Security-Policy)를 붙인다.
 * Actuator는 여기서 다루지 않는다. 관리 포트로 분리했고 바깥에는 nginx가 health만 연다(docs/decisions/infra.md "actuator는 관리 포트로 분리한다").
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, DeckRepository deckRepository,
			DeckUsageRecorder deckUsage,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver handlerExceptionResolver,
			StorageProperties storage, @Value("${app.image.public-base-url}") String imagePublicBaseUrl,
			@Value("${app.pdf.image-base-url}") String printImageBaseUrl,
			@Value("${app.stock.preview-origins}") List<String> stockPreviewOrigins) throws Exception {
		String contentSecurityPolicy = ContentSecurityPolicy.build(List.of(imagePublicBaseUrl, printImageBaseUrl),
				stockPreviewOrigins, storage.presignEndpoint(), printImageBaseUrl);
		return http
			// 인증에 쿠키를 쓰지 않는다(토큰은 Authorization 헤더). 브라우저가 자동으로 붙여 보내는 것이 없으니 CSRF 공격이 성립하지 않는다.
			.csrf(csrf -> csrf.disable())
			// 서버가 세션을 만들지 않는다. 요청마다 토큰으로 판단한다.
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.authorizeHttpRequests(auth -> auth
				// 편집 API는 단수 경로다. 토큰이 "어떤 덱인지"를 정한다. 덱 생성(/api/decks)과 공유 조회(/api/p)는 토큰 없이 열려 있다.
				.requestMatchers("/api/deck", "/api/deck/**").authenticated()
					// 소재 검색은 덱의 내용과 무관하지만 편집 토큰을 가진 사람만 쓴다(외부 API 한도 보호).
					.requestMatchers(EditTokenAuthenticationFilter.STOCK_PHOTOS_PATH).authenticated()
				.anyRequest().permitAll())
			// 경로 규칙을 검사하는 필터(AuthorizationFilter)보다 먼저 토큰을 읽어 인증 정보를 올려 둔다.
			// 필터를 빈으로 등록하지 않고 여기서 직접 만든다. 빈으로 두면 Spring Boot가 서블릿 필터로 한 번 더 등록한다.
			.addFilterBefore(new EditTokenAuthenticationFilter(deckRepository, deckUsage, handlerExceptionResolver),
					AuthorizationFilter.class)
			// 인증이 없어 막힌 요청의 401 응답을 다른 에러와 같은 모양으로 만든다.
			.exceptionHandling(handling -> handling
				.authenticationEntryPoint(new ProblemAuthenticationEntryPoint(handlerExceptionResolver)))
			// Security 필터를 지나는 모든 응답(화면, API, 에러)에 붙는다.
			.headers(headers -> headers
				// 다른 사이트로 나가는 요청에 우리 주소를 알리지 않는다. 공유 링크는 경로에 토큰이 있어서(/p/{공유 토큰}),
				// 이 헤더가 없으면 화면이 부르는 외부 주소(이미지 저장소)에 그 주소가 Referer로 전해진다.
				.referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER))
				.contentSecurityPolicy(csp -> csp.policyDirectives(contentSecurityPolicy)))
			.build();
	}

}
