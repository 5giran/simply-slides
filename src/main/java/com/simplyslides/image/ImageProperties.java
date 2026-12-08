package com.simplyslides.image;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * 이미지 기능의 상한과 설정. 값은 application.properties의 app.image.* 한 곳에 있다(이유도 거기 적었다).
 *
 * @param publicBaseUrl 크기별 WebP가 공개되는 주소의 앞부분
 * @param maxUploadSize 업로드 파일 크기 상한
 * @param maxImagesPerDeck 덱당 이미지 수 상한
 * @param uploadUrlTtl presigned 업로드 URL이 유효한 시간
 * @param webpQuality 손실 WebP 품질(0~100)
 */
@ConfigurationProperties("app.image")
public record ImageProperties(String publicBaseUrl, DataSize maxUploadSize, int maxImagesPerDeck,
		Duration uploadUrlTtl, int webpQuality) {
}
