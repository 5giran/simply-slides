package com.simplyslides.urlimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.Properties;

import org.junit.jupiter.api.Test;

/**
 * 운영에 나가는 기본값이 명세의 상한과 같은지 본다 (docs/acceptance.md 0절).
 * 통합 테스트는 읽기 시간 상한을 줄여서 돈다. 여기서는 테스트 설정이 덮어쓰기 전의 파일을 읽는다.
 */
class UrlImportDefaultsTests {

	@Test
	void 운영_기본값은_연결_3초_읽기_10초_20MB_리다이렉트_3번_동시_2_대기_10_IP별_1분_10번이다() throws Exception {
		Properties defaults = new Properties();
		try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
			defaults.load(in);
		}

		assertThat(defaults.getProperty("app.url-import.connect-timeout")).isEqualTo("3s");
		assertThat(defaults.getProperty("app.url-import.read-timeout")).isEqualTo("10s");
		assertThat(defaults.getProperty("app.url-import.max-size")).isEqualTo("20MB");
		assertThat(defaults.getProperty("app.url-import.max-redirects")).isEqualTo("3");
		assertThat(defaults.getProperty("app.url-import.concurrency")).isEqualTo("2");
		assertThat(defaults.getProperty("app.url-import.queue-capacity")).isEqualTo("10");
		assertThat(defaults.getProperty("app.rate-limit.limits.url-import")).isEqualTo("10");
	}

	// 연결하지 않는 주소는 설정으로 바꿀 수 없어야 한다. 그런 이름의 설정이 생기면 이 테스트가 알려 준다.
	@Test
	void 주소_검사를_끄거나_허용_주소를_더하는_설정은_없다() throws Exception {
		Properties defaults = new Properties();
		try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
			defaults.load(in);
		}

		assertThat(defaults.stringPropertyNames()).filteredOn(name -> name.startsWith("app.url-import."))
			.containsExactlyInAnyOrder("app.url-import.connect-timeout", "app.url-import.read-timeout",
					"app.url-import.max-size", "app.url-import.max-redirects", "app.url-import.concurrency",
					"app.url-import.queue-capacity", "app.url-import.retry-after");
		assertThat(UrlImportProperties.class.getRecordComponents()).extracting(java.lang.reflect.RecordComponent::getName)
			.containsExactlyInAnyOrder("connectTimeout", "readTimeout", "maxSize", "maxRedirects", "concurrency",
					"queueCapacity", "retryAfter");
	}

}
