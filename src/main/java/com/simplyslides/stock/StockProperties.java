package com.simplyslides.stock;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * 무료 소재(Pixabay)의 상한과 설정. 값은 application.properties의 app.stock.* 한 곳에 있다(이유도 거기 적었다).
 *
 * @param apiUrl Pixabay API 주소
 * @param apiKey Pixabay API 키. 비어 있으면 Pixabay를 부르지 않는다(앱은 뜬다)
 * @param timeout API 호출 한 번의 시간 상한(연결부터 응답 본문까지)
 * @param cacheTtl 검색 결과와 사진 조회 결과를 캐시에 두는 시간
 * @param retryAfter 사진 조회에 실패했을 때 응답(503 STOCK_UNAVAILABLE)의 Retry-After
 * @param download 고른 사진을 Pixabay 이미지 서버에서 내려받을 때의 상한
 */
@ConfigurationProperties("app.stock")
public record StockProperties(URI apiUrl, String apiKey, Duration timeout, Duration cacheTtl, Duration retryAfter,
		Download download) {

	/**
	 * @param allowedOrigins 내려받아도 되는 곳(scheme://host). 정확히 일치해야 한다. 리다이렉트로 옮겨 간 주소도 같은 검사를 받는다
	 * @param connectTimeout 연결 시간 상한
	 * @param readTimeout 요청을 보낸 때부터 본문을 다 받을 때까지의 상한
	 * @param maxSize 내려받는 파일 크기 상한. 받으면서 센다
	 * @param maxRedirects 따라가는 리다이렉트 수 상한
	 */
	public record Download(Set<String> allowedOrigins, Duration connectTimeout, Duration readTimeout,
			DataSize maxSize, int maxRedirects) {
	}

}
