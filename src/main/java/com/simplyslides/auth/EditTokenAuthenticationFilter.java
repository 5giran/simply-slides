package com.simplyslides.auth;

import java.io.IOException;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.simplyslides.deck.DeckRepository;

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

	private final DeckRepository deckRepository;

	public EditTokenAuthenticationFilter(DeckRepository deckRepository) {
		this.deckRepository = deckRepository;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (header != null && header.startsWith(BEARER)) {
			String token = header.substring(BEARER.length()).trim();
			deckRepository.findByEditTokenHash(Tokens.sha256Hex(token)).ifPresent(deck -> {
				SecurityContext context = SecurityContextHolder.createEmptyContext();
				context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(deck, null, List.of()));
				SecurityContextHolder.setContext(context);
			});
		}
		chain.doFilter(request, response);
	}

}
