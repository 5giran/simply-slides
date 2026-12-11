package com.simplyslides.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.util.Properties;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 내려받아도 되는 주소의 규칙 (docs/acceptance.md 4절 "가져오기").
 * 통합 테스트는 허용 목록을 가짜 서버로 바꿔서 돈다. 운영 기본값이 명세의 두 호스트인지는 여기서 본다.
 */
class StockDownloadRulesTests {

	static final Set<String> PRODUCTION = Set.of("https://pixabay.com", "https://cdn.pixabay.com");

	@Test
	void 운영_기본값의_허용_목록은_https의_pixabay_com과_cdn_pixabay_com_둘뿐이다() throws Exception {
		Properties defaults = new Properties();
		try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
			defaults.load(in);
		}

		assertThat(Set.of(defaults.getProperty("app.stock.download.allowed-origins").split(","))).isEqualTo(PRODUCTION);
		assertThat(defaults.getProperty("app.stock.download.connect-timeout")).isEqualTo("3s");
		assertThat(defaults.getProperty("app.stock.download.read-timeout")).isEqualTo("10s");
		assertThat(defaults.getProperty("app.stock.download.max-size")).isEqualTo("20MB");
		assertThat(defaults.getProperty("app.stock.download.max-redirects")).isEqualTo("3");
		assertThat(defaults.getProperty("app.stock.timeout")).isEqualTo("3s");
		assertThat(defaults.getProperty("app.stock.cache-ttl")).isEqualTo("24h");
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://pixabay.com/get/abc_1280.jpg", "https://cdn.pixabay.com/photo/2013/05/26/a_150.jpg",
			"HTTPS://PIXABAY.COM/get/abc_1280.jpg" })
	void 허용_목록의_주소는_통과한다(String url) {
		assertThat(PixabayClient.requireAllowed(url, PRODUCTION).toString()).isEqualTo(url);
	}

	@ParameterizedTest
	@ValueSource(strings = {
			// 끝이 같을 뿐인 호스트, 앞이 같을 뿐인 호스트, 다른 하위 도메인
			"https://evilpixabay.com/get/a.jpg", "https://pixabay.com.evil.example/get/a.jpg",
			"https://www.pixabay.com/get/a.jpg", "https://get.cdn.pixabay.com/a.jpg",
			// https가 아님
			"http://pixabay.com/get/a.jpg", "ftp://pixabay.com/a.jpg", "file:///etc/passwd",
			// user@host: 진짜 호스트는 @ 뒤다
			"https://pixabay.com@evil.example/a.jpg", "https://user:pass@pixabay.com/a.jpg",
			// 포트를 바꾼 주소, 내부 주소, 호스트가 없는 주소, 읽을 수 없는 주소
			"https://pixabay.com:8443/get/a.jpg", "https://169.254.169.254/latest/meta-data/", "https://localhost/a.jpg",
			"https:///get/a.jpg", "//pixabay.com/get/a.jpg", "/get/a.jpg", "https://pixabay.com\\@evil.example/a.jpg",
			"" })
	void 허용_목록과_정확히_일치하지_않는_주소는_거부한다(String url) {
		assertThatThrownBy(() -> PixabayClient.requireAllowed(url, PRODUCTION))
			.isInstanceOfSatisfying(StockDownloadException.class, e -> assertThat(e.gone()).isFalse());
	}

}
