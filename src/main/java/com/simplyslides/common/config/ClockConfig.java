package com.simplyslides.common.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 지금 시각을 읽는 시계. "1분이 지나면 다시 된다" 같은 규칙을 테스트가 실제로 기다리지 않고 시계를 돌려 확인할 수 있게 빈으로 둔다.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

}
