package com.simplyslides.pdf;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 덱이 없어진 PDF 파일 정리의 설정. 값은 application.properties의 app.pdf.file-cleanup.* 한 곳에 있다(이유도 거기 적었다).
 * 정리가 도는 간격(interval)은 여기 없다. @Scheduled가 설정에서 바로 읽는다(PdfFileCleanupJob).
 *
 * @param enabled 꺼져 있으면 예약 작업은 돌아도 아무것도 지우지 않는다
 * @param batchSize 한 번 실행에 저장소에서 읽는 파일 수(S3 API의 상한인 1,000 이하)
 * @param maxRunTime 한 번 실행의 시간 상한. 넘으면 멈추고 남은 것은 다음 실행이 지운다
 */
@ConfigurationProperties("app.pdf.file-cleanup")
public record PdfFileCleanupProperties(boolean enabled, int batchSize, Duration maxRunTime) {
}
