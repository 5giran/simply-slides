package com.simplyslides.auth;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.web.servlet.HandlerExceptionResolver;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 인증이 필요한 경로에 편집 토큰 없이(또는 틀린 토큰으로) 들어왔을 때 401 응답을 만든다.
 * Security 필터는 컨트롤러보다 앞에서 돌아서, 여기서 나가는 응답은 GlobalExceptionHandler를 저절로 거치지 않는다.
 * 그래서 컨트롤러 예외를 처리하는 같은 처리기(HandlerExceptionResolver)에 예외를 직접 넘긴다.
 * 에러 모양(Problem Details + code)을 만드는 코드는 한 곳으로 유지된다.
 */
public class ProblemAuthenticationEntryPoint implements AuthenticationEntryPoint {

	private final HandlerExceptionResolver handlerExceptionResolver;

	public ProblemAuthenticationEntryPoint(HandlerExceptionResolver handlerExceptionResolver) {
		this.handlerExceptionResolver = handlerExceptionResolver;
	}

	@Override
	public void commence(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException authException) {
		// 401에는 어떤 방식으로 인증해야 하는지 알리는 헤더를 붙인다(RFC 9110).
		response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		handlerExceptionResolver.resolveException(request, response, null,
				new ApiException(ErrorCode.INVALID_TOKEN, "편집 토큰이 없거나 맞지 않습니다."));
	}

}
