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
 * @param webpQuality 손실 WebP 품질(0~100). 품질 탐색을 끄면 모든 이미지에 이 값을 쓴다
 * @param qualitySearch 이미지마다 품질을 찾는 탐색의 설정
 * @param maxPixels 디코딩 전에 헤더로 검사하는 픽셀 수(가로 x 세로) 상한
 * @param decodeBudget 이미지 한 장을 픽셀로 풀 때 쓰는 메모리의 상한
 * @param mergedIdTtl 같은 덱의 중복 이미지를 합친 뒤 "새 ID → 먼저 있던 ID"를 기억하는 시간
 * @param processing 처리 대기열의 상한
 * @param cleanup 예약 정리가 지우는 기준
 */
@ConfigurationProperties("app.image")
public record ImageProperties(String publicBaseUrl, DataSize maxUploadSize, int maxImagesPerDeck,
		Duration uploadUrlTtl, int webpQuality, QualitySearch qualitySearch, long maxPixels, DataSize decodeBudget,
		Duration mergedIdTtl, Processing processing, Cleanup cleanup) {

	/**
	 * 이미지마다, 크기마다 품질을 낮춰 가며 화질 기준을 넘는 가장 낮은 품질을 찾는다(ImageConverter).
	 *
	 * @param enabled 끄면 고정 품질(webpQuality)로 변환한다
	 * @param minSsim 변환한 결과가 변환 전과 이만큼은 같아야 한다(SSIM, 0~1)
	 * @param minQuality 해 보는 가장 낮은 품질
	 * @param maxQuality 해 보는 가장 높은 품질. 이것도 기준을 못 넘으면 이 품질로 저장한다
	 * @param step 품질 후보 사이의 간격
	 */
	public record QualitySearch(boolean enabled, double minSsim, int minQuality, int maxQuality, int step) {
	}

	/**
	 * @param concurrency 동시에 처리하는 이미지 수
	 * @param queueCapacity 처리를 기다리는 이미지 수. 넘으면 503 QUEUE_FULL
	 * @param timeout 이미지 하나의 처리 시간 상한. 넘으면 FAILED(PROCESSING_TIMEOUT)
	 * @param retryAfter 대기열이 찼을 때 응답의 Retry-After
	 */
	public record Processing(int concurrency, int queueCapacity, Duration timeout, Duration retryAfter) {
	}

	/**
	 * 정리가 도는 간격(app.image.cleanup.interval)은 여기 없다. @Scheduled가 설정에서 바로 읽는다(ImageCleanupJob).
	 *
	 * @param failedAfter FAILED가 된 뒤 이 시간이 지나면 지운다
	 * @param uploadingGrace UPLOADING은 업로드 URL의 유효 시간(uploadUrlTtl)이 지나고도 이만큼 더 기다렸다가 지운다
	 * @param batchSize 정리 대상을 한 번에 읽는 수
	 */
	public record Cleanup(Duration failedAfter, Duration uploadingGrace, int batchSize) {
	}

}
