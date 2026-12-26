package com.simplyslides.urlimport;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * URL로 이미지 가져오기의 상한. 값은 application.properties의 app.url-import.* 한 곳에 있다(이유도 거기 적었다).
 * 연결하지 않는 주소 대역은 여기 없다. 설정이 아니라 코드의 상수다(PublicAddress).
 *
 * @param connectTimeout 이름 풀이와 TCP 연결 각각의 시간 상한
 * @param readTimeout 첫 연결 뒤 본문을 다 받을 때까지의 전체 시간 상한. 리다이렉트를 따라가는 시간도 여기서 쓴다
 * @param maxSize 내려받는 파일 크기 상한. 받으면서 센다
 * @param maxRedirects 따라가는 리다이렉트 수 상한
 * @param concurrency 동시에 내려받는 수
 * @param queueCapacity 내려받기를 기다리는 수. 넘으면 503 QUEUE_FULL
 * @param retryAfter 대기열이 찼을 때 응답의 Retry-After
 */
@ConfigurationProperties("app.url-import")
public record UrlImportProperties(Duration connectTimeout, Duration readTimeout, DataSize maxSize, int maxRedirects,
		int concurrency, int queueCapacity, Duration retryAfter) {
}
