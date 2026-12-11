package com.simplyslides.stock;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 무료 소재(Pixabay)의 상한과 설정. 값은 application.properties의 app.stock.* 한 곳에 있다(이유도 거기 적었다).
 *
 * @param apiUrl Pixabay API 주소
 * @param apiKey Pixabay API 키. 비어 있으면 Pixabay를 부르지 않는다(앱은 뜬다)
 * @param timeout API 호출 한 번의 시간 상한(연결부터 응답 본문까지)
 * @param cacheTtl 검색 결과를 캐시에 두는 시간
 */
@ConfigurationProperties("app.stock")
public record StockProperties(URI apiUrl, String apiKey, Duration timeout, Duration cacheTtl) {
}
