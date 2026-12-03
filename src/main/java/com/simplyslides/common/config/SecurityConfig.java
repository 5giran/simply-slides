package com.simplyslides.common.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * 요청이 컨트롤러에 닿기 전에 지나가는 Security 필터 묶음.
 * 지금은 전부 허용한다. 편집 토큰 인증은 #5, 보안 헤더와 Actuator 노출 제한은 #13에서 좁힌다.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		return http
			// 인증에 쿠키를 쓰지 않는다(토큰은 Authorization 헤더). 브라우저가 자동으로 붙여 보내는 것이 없으니 CSRF 공격이 성립하지 않는다.
			.csrf(csrf -> csrf.disable())
			// 서버가 세션을 만들지 않는다. 요청마다 토큰으로 판단한다.
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
			.build();
	}

}
