package com.simplyslides.auth;

import java.io.IOException;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.simplyslides.deck.DeckRepository;
import com.simplyslides.deck.DeckUsageRecorder;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Authorization: Bearer {편집 토큰} 헤더로 "어떤 덱의 편집 권한인지"를 정한다.
 * 토큰을 해시해 덱을 찾고, 찾으면 그 덱을 이 요청의 인증 정보로 올려 둔다(컨트롤러가 @AuthenticationPrincipal로 받는다).
 * 못 찾으면 아무것도 하지 않는다. 401을 낼지는 SecurityConfig의 경로 규칙이 정한다.
 * 토큰은 헤더에서만 읽고 로그에 남기지 않는다.
 */
public class EditTokenAuthenticationFilter extends OncePerRequestFilter {

	private static final String BEARER = "Bearer ";

	/** 소재 검색. /api/deck 아래가 아니지만 편집 토큰을 요구한다. */
	public static final String STOCK_PHOTOS_PATH = "/api/stock-photos";

	private final DeckRepository deckRepository;

	private final DeckUsageRecorder deckUsage;

	public EditTokenAuthenticationFilter(DeckRepository deckRepository, DeckUsageRecorder deckUsage) {
		this.deckRepository = deckRepository;
		this.deckUsage = deckUsage;
	}

	/**
	 * 편집 토큰을 쓰는 요청(/api/deck 아래, 소재 검색)이 아니면 건너뛴다.
	 * 인쇄용 조회(/api/print)도 Bearer 헤더를 쓰는데, 거기 실린 것은 렌더링 토큰이다. 건너뛰지 않으면 그 토큰으로 덱을 찾는 쿼리가 헛돈다.
	 * 건너뛴 요청은 인증 정보가 없는 요청이 될 뿐이다. 경로를 잘못 판단해도 편집 API가 열리지는 않는다(401).
	 */
	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String path = request.getRequestURI();
		return !(path.equals("/api/deck") || path.startsWith("/api/deck/") || path.equals(STOCK_PHOTOS_PATH));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (header != null && header.startsWith(BEARER)) {
			String token = header.substring(BEARER.length()).trim();
			deckRepository.findByEditTokenHash(Tokens.sha256Hex(token)).ifPresent(deck -> {
				// 편집 토큰으로 온 요청은 모두 이 덱이 "쓰인" 것이다. 하루에 한 번만 DB에 쓴다(DeckUsageRecorder).
				deckUsage.record(deck.getId(), deck.getLastUsedAt());
				SecurityContext context = SecurityContextHolder.createEmptyContext();
				context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(deck, null, List.of()));
				SecurityContextHolder.setContext(context);
			});
		}
		chain.doFilter(request, response);
	}

}
