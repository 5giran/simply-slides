package com.simplyslides.image;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.simplyslides.image.ImageFileRemover.Outcome;

/**
 * 어느 덱도 쓰지 않는 이미지 파일을 지우는 예약 작업. 이미지 파일은 내용 해시로 한 벌만 두고 여러 덱이 함께 쓴다.
 * 덱이나 덱 이미지가 지워져도(사용자가 지웠든 예약 정리가 지웠든) 파일은 남는다. 다른 덱이 쓰고 있을 수 있어서다.
 * 마지막으로 쓰던 덱 이미지가 없어진 파일을 여기서 찾아 지운다.
 *
 * - 후보는 트랜잭션 없이 읽고, 파일 하나를 트랜잭션 하나로 지운다(ImageFileRemover). 삭제 문장이 "지금도 아무도 쓰지 않는가"를 다시 확인한다.
 * - 만든 지 얼마 안 된 파일은 건드리지 않는다(minAge). 파일 행은 덱 이미지에 이어지기 직전에 만들어져서, 그 사이에는 아무도 쓰지 않는 것처럼 보인다.
 * - 저장소 삭제가 실패하면 그 실행을 멈춘다. 저장소가 안 되는 동안 계속하면 행만 지워지고 파일이 줄줄이 남는다.
 * - 한 번 실행은 파일 수(batchSize)와 시간(maxRunTime)에 상한이 있다. 예약 작업은 스레드 하나에서 차례로 돌아서,
 *   저장소가 느릴 때 이 작업이 오래 붙잡으면 다른 예약 작업이 밀린다.
 * - 설정(app.image.file-cleanup.enabled)으로 켰을 때만 지운다. 기본값은 꺼짐이다.
 */
@Component
public class ImageFileCleanupJob {

	private static final Logger log = LoggerFactory.getLogger(ImageFileCleanupJob.class);

	private final ImageFileRepository imageFiles;

	private final ImageFileRemover remover;

	private final ImageFileCleanupProperties properties;

	ImageFileCleanupJob(ImageFileRepository imageFiles, ImageFileRemover remover,
			ImageFileCleanupProperties properties) {
		this.imageFiles = imageFiles;
		this.remover = remover;
		this.properties = properties;
	}

	/** 지운 파일 수(행과 저장소 파일을 모두 지운 것)를 돌려준다. */
	@Scheduled(fixedDelayString = "${app.image.file-cleanup.interval}",
			initialDelayString = "${app.image.file-cleanup.interval}")
	public int run() {
		if (!properties.enabled()) {
			return 0;
		}
		long startedAt = System.nanoTime();
		Instant createdBefore = Instant.now().minus(properties.minAge());
		int removed = 0;
		for (ImageFile file : imageFiles.findUnused(createdBefore, Limit.of(properties.batchSize()))) {
			if (System.nanoTime() - startedAt > properties.maxRunTime().toNanos()) {
				log.warn("이미지 파일 정리가 {}초를 넘어 멈춤. 남은 것은 다음 실행 때 지운다", properties.maxRunTime().toSeconds());
				break;
			}
			Outcome outcome = remove(file);
			if (outcome == Outcome.REMOVED) {
				removed++;
			}
			if (outcome == Outcome.FILES_LEFT) {
				log.warn("저장소 삭제가 실패해 이미지 파일 정리를 멈춤. 남은 것은 다음 실행 때 지운다");
				break;
			}
		}
		if (removed > 0) {
			log.info("어느 덱도 쓰지 않는 이미지 파일 {}개를 지웠다", removed);
		}
		return removed;
	}

	// 파일 하나가 실패해도(잠금을 오래 기다리다 시간 초과 등) 나머지는 이어서 지운다.
	private Outcome remove(ImageFile file) {
		try {
			return remover.removeIfUnused(file);
		}
		catch (RuntimeException failed) {
			// 행 삭제가 커밋되지 않았다. 행이 남아 있으므로 다음 실행 때 다시 후보가 된다.
			log.warn("이미지 파일 {} 정리 실패. 다음 실행 때 다시 한다", file.getId(), failed);
			return Outcome.IN_USE;
		}
	}

}
