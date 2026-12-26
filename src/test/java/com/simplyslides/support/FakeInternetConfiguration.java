package com.simplyslides.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * URL로 가져오기 테스트가 TestcontainersConfiguration과 함께 가져다 쓴다. 앱이 바깥 인터넷 대신 가짜 인터넷을 쓰게 한다.
 * 바뀌는 것은 "이름 풀이"와 "소켓이 실제로 닿는 곳"뿐이다(FakeInternet). 주소를 검사하는 규칙과 내려받는 코드는 운영 그대로다.
 * 읽기 시간 상한(10초)만 테스트가 실제로 기다리지 않게 1초로 줄인다. 크기 상한(20MB), 리다이렉트 수(3), 대기열(2/10)은 운영 값이다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class FakeInternetConfiguration {

	/** 가짜 웹 서버가 "시간 안에 답하지 않는" 경우를 만들 때 쓰는 지연. 아래 읽기 시간 상한(1초)보다 길다. */
	public static final java.time.Duration TOO_SLOW = java.time.Duration.ofSeconds(3);

	// 앱의 OutboundNetwork 대신 이것이 주입된다. 운영 코드에는 이 클래스가 없다(테스트 소스에만 있다).
	@Bean
	@Primary
	FakeInternet fakeInternet() {
		return new FakeInternet();
	}

	// 테스트 컨텍스트가 닫힐 때 서버도 닫힌다(close).
	@Bean
	FakeWeb fakeWeb() {
		return new FakeWeb();
	}

	@Bean
	DynamicPropertyRegistrar urlImportProperties() {
		return registry -> registry.add("app.url-import.read-timeout", () -> "1s");
	}

}
