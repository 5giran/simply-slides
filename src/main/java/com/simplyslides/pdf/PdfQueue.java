package com.simplyslides.pdf;

import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * PDF 작업을 요청 스레드 밖에서 만든다. 요청은 202로 바로 끝나고, 화면은 상태를 조회해서 결과를 안다.
 * 이미지 처리 대기열(ImageProcessingQueue)과 같은 모양이고 상한만 다르다: 동시에 1개, 기다리는 것은 5개까지.
 * 크롬은 렌더링 한 번에 수백 MB를 쓴다. 동시에 몇 개를 그리는지가 곧 Gotenberg 컨테이너의 메모리 사용량이다.
 * 대기열은 이 서버의 메모리에 있다. 서버가 재시작하면 기다리던 작업과 그리던 작업은 사라진다.
 */
@Component
public class PdfQueue {

	private static final Logger log = LoggerFactory.getLogger(PdfQueue.class);

	// 스레드 수가 고정이고(늘지 않는다) 대기열 길이가 정해진 스레드 풀. 둘 다 차면 execute가 예외를 던진다.
	private final ThreadPoolExecutor workers;

	private final PdfRenderer renderer;

	private final PdfExportRepository exports;

	PdfQueue(PdfRenderer renderer, PdfExportRepository exports, PdfProperties properties) {
		this.renderer = renderer;
		this.exports = exports;
		this.workers = new ThreadPoolExecutor(properties.concurrency(), properties.concurrency(), 0, TimeUnit.SECONDS,
				new ArrayBlockingQueue<>(properties.queueCapacity()),
				Thread.ofPlatform().name("pdf-worker-", 1).factory());
	}

	/** 대기열에 넣는다. 그리는 중인 것과 기다리는 것이 모두 차 있으면 넣지 않고 false를 돌려준다(기다리게 하지 않는다). */
	public boolean submit(long jobId) {
		try {
			workers.execute(() -> renderer.run(jobId));
			return true;
		}
		catch (RejectedExecutionException full) {
			return false;
		}
	}

	/**
	 * 서버가 시작할 때 QUEUED·RENDERING으로 남아 있는 작업은 FAILED로 끝낸다.
	 * 서버가 한 대라서, 시작 시점에 끝나지 않은 행은 재시작으로 끊긴 작업뿐이다. 그대로 두면 화면이 끝없이 기다린다.
	 * 다시 그리지는 않는다. 사용자가 다시 요청하면 같은 작업을 다시 만든다.
	 */
	@EventListener(ApplicationReadyEvent.class)
	public void failInterrupted() {
		int failed = exports.failAllUnfinished(PdfFailureReason.INTERRUPTED.name(), Instant.now());
		if (failed > 0) {
			log.warn("재시작으로 끊긴 PDF 작업 {}건을 FAILED로 바꿨다", failed);
		}
	}

	// 서버가 내려갈 때 처리 스레드를 인터럽트한다. 기다리던 Gotenberg 호출이 끊긴다.
	@PreDestroy
	void shutdown() {
		workers.shutdownNow();
	}

}
