package com.simplyslides.image;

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
 * 완료 알림을 받은 이미지와 Pixabay에서 가져오는 이미지를 요청 스레드 밖에서 처리한다. 요청은 202로 바로 끝나고, 화면은 상태를 조회해서 결과를 안다.
 * 동시에 처리하는 수와 기다리는 수에 상한이 있다. 이미지 디코딩은 한 장에 수십~수백 MB를 쓰므로,
 * 동시에 몇 장을 푸는지가 곧 메모리 사용량이다. 상한이 없으면 업로드가 몰릴 때 힙이 바닥나 서버 전체가 멈춘다.
 * 대기열은 이 서버의 메모리에 있다. 서버가 재시작하면 기다리던 작업과 처리 중이던 작업은 사라진다.
 */
@Component
public class ImageProcessingQueue {

	private static final Logger log = LoggerFactory.getLogger(ImageProcessingQueue.class);

	// 스레드 수가 고정이고(늘지 않는다) 대기열 길이가 정해진 스레드 풀. 둘 다 차면 execute가 예외를 던진다.
	private final ThreadPoolExecutor workers;

	private final ImageProcessor processor;

	private final DeckImageRepository deckImages;

	ImageProcessingQueue(ImageProcessor processor, DeckImageRepository deckImages, ImageProperties properties) {
		this.processor = processor;
		this.deckImages = deckImages;
		ImageProperties.Processing limits = properties.processing();
		this.workers = new ThreadPoolExecutor(limits.concurrency(), limits.concurrency(), 0, TimeUnit.SECONDS,
				new ArrayBlockingQueue<>(limits.queueCapacity()),
				Thread.ofPlatform().name("image-worker-", 1).factory());
	}

	/** 대기열에 넣는다. 처리 중인 것과 기다리는 것이 모두 차 있으면 넣지 않고 false를 돌려준다(기다리게 하지 않는다). */
	public boolean submit(long deckImageId) {
		return submit(() -> processor.run(deckImageId));
	}

	/**
	 * 처리 전에 할 일(prepare)이 있는 이미지를 넣는다. Pixabay 사진은 서버가 먼저 내려받아야 한다.
	 * 내려받기도 처리 스레드가 한다. 요청 스레드가 하면 느린 내려받기만큼 요청이 묶이고, 동시에 내려받는 수에 상한이 없어진다.
	 */
	public boolean submit(long deckImageId, Runnable prepare) {
		return submit(() -> processor.run(deckImageId, prepare));
	}

	private boolean submit(Runnable work) {
		try {
			workers.execute(work);
			return true;
		}
		catch (RejectedExecutionException full) {
			return false;
		}
	}

	/**
	 * 서버가 시작할 때 PROCESSING으로 남아 있는 이미지는 FAILED로 끝낸다.
	 * 서버가 한 대라서, 시작 시점에 PROCESSING인 행은 재시작으로 끊긴 작업뿐이다. 그대로 두면 화면이 끝없이 기다린다.
	 * 다시 처리하지 않는 이유는 docs/decisions/image.md "이미지 처리: 상한 안에서만 돈다"에 적었다.
	 */
	@EventListener(ApplicationReadyEvent.class)
	public void failInterrupted() {
		int failed = deckImages.failAllProcessing(ImageFailureReason.PROCESSING_TIMEOUT.name(), Instant.now());
		if (failed > 0) {
			log.warn("재시작으로 끊긴 이미지 처리 {}건을 FAILED로 바꿨다", failed);
		}
	}

	// 서버가 내려갈 때 처리 스레드를 인터럽트한다. cwebp 프로세스가 남지 않는다.
	@PreDestroy
	void shutdown() {
		workers.shutdownNow();
	}

}
