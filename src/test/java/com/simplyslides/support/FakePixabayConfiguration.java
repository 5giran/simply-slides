package com.simplyslides.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * 앱이 진짜 Pixabay 대신 가짜 서버를 부르게 한다. 소재 테스트가 TestcontainersConfiguration과 함께 가져다 쓴다.
 * 시간 상한(API 3초, 내려받기 10초)은 테스트가 실제로 기다리지 않게 1초로 줄인다.
 * 내려받아도 되는 곳은 가짜 서버 하나로 바꾼다. 나머지 설정은 운영 값 그대로다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class FakePixabayConfiguration {

	/** 가짜 서버가 "시간 안에 답하지 않는" 경우를 만들 때 쓰는 지연. 아래 시간 상한(1초)보다 길다. */
	public static final java.time.Duration TOO_SLOW = java.time.Duration.ofSeconds(3);

	// 테스트 컨텍스트가 닫힐 때 서버도 닫힌다(close).
	@Bean
	FakePixabay fakePixabay() {
		return new FakePixabay();
	}

	@Bean
	DynamicPropertyRegistrar stockProperties(FakePixabay pixabay) {
		return registry -> {
			registry.add("app.stock.api-url", pixabay::apiUrl);
			registry.add("app.stock.api-key", () -> FakePixabay.API_KEY);
			registry.add("app.stock.timeout", () -> "1s");
			// 운영에서는 https://pixabay.com, https://cdn.pixabay.com 이다(StockDownloadRulesTests가 기본값을 확인한다).
			registry.add("app.stock.download.allowed-origins", pixabay::origin);
			registry.add("app.stock.download.read-timeout", () -> "1s");
		};
	}

}
