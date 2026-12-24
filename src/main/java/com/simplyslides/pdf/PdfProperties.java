package com.simplyslides.pdf;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * PDF 내보내기의 상한과 설정. 값은 application.properties의 app.pdf.* 한 곳에 있다(이유도 거기 적었다).
 *
 * @param gotenbergUrl 앱이 Gotenberg를 부르는 주소(내부망)
 * @param appBaseUrl Gotenberg의 크롬이 우리 인쇄 화면을 여는 주소(내부망). 사용자가 쓰는 주소가 아니다
 * @param imageBaseUrl 인쇄 화면이 이미지를 받는 주소의 앞부분. Gotenberg 컨테이너에서 닿아야 한다
 * @param imageWidth PDF에 넣는 사진의 가로 상한. 인쇄 화면은 이 크기 이하에서 사진이 그려지는 폭에 맞는 것을 고른다
 * @param concurrency 동시에 렌더링하는 수
 * @param queueCapacity 렌더링을 기다리는 작업 수. 넘으면 503 QUEUE_FULL
 * @param renderTimeout 렌더링 한 번의 시간 상한. 넘으면 FAILED(RENDER_TIMEOUT)
 * @param renderTokenTtl 렌더링 토큰이 유효한 시간
 * @param retryAfter 대기열이 찼을 때 응답의 Retry-After
 * @param downloadUrlTtl 다운로드 주소(presigned GET)가 유효한 시간
 */
@ConfigurationProperties("app.pdf")
public record PdfProperties(URI gotenbergUrl, String appBaseUrl, String imageBaseUrl, int imageWidth,
		int concurrency, int queueCapacity, Duration renderTimeout, Duration renderTokenTtl, Duration retryAfter,
		Duration downloadUrlTtl) {
}
