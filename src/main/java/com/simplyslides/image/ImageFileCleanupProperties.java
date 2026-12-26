package com.simplyslides.image;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 어느 덱도 쓰지 않는 이미지 파일 정리의 설정. 값은 application.properties의 app.image.file-cleanup.* 한 곳에 있다(이유도 거기 적었다).
 * 정리가 도는 간격(interval)은 여기 없다. @Scheduled가 설정에서 바로 읽는다(ImageFileCleanupJob).
 *
 * @param enabled 꺼져 있으면 예약 작업은 돌아도 아무것도 지우지 않는다
 * @param minAge 만든 지 이 시간이 안 된 파일은 아무도 쓰지 않아도 건드리지 않는다
 * @param batchSize 한 번 실행에 지우는 파일 수의 상한
 * @param maxRunTime 한 번 실행의 시간 상한. 넘으면 멈추고 남은 것은 다음 실행이 지운다
 */
@ConfigurationProperties("app.image.file-cleanup")
public record ImageFileCleanupProperties(boolean enabled, Duration minAge, int batchSize, Duration maxRunTime) {
}
