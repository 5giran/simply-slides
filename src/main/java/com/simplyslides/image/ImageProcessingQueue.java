package com.simplyslides.image;

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * 완료 알림을 받은 이미지를 요청 스레드 밖에서 처리한다. 요청은 202로 바로 끝나고, 화면은 상태를 조회해서 결과를 안다.
 * 대기열은 이 서버의 메모리에 있다. 서버가 재시작하면 기다리던 작업과 처리 중이던 작업은 사라진다.
 */
@Component
public class ImageProcessingQueue {

	private static final Logger log = LoggerFactory.getLogger(ImageProcessingQueue.class);

	private final ExecutorService workers = Executors.newCachedThreadPool();

	private final ImageProcessor processor;

	private final DeckImageRepository deckImages;

	ImageProcessingQueue(ImageProcessor processor, DeckImageRepository deckImages) {
		this.processor = processor;
		this.deckImages = deckImages;
	}

	public void submit(long deckImageId) {
		workers.execute(() -> processor.run(deckImageId));
	}

	/**
	 * 서버가 시작할 때 PROCESSING으로 남아 있는 이미지는 FAILED로 끝낸다.
	 * 서버가 한 대라서, 시작 시점에 PROCESSING인 행은 재시작으로 끊긴 작업뿐이다. 그대로 두면 화면이 끝없이 기다린다.
	 * 다시 처리하지 않는 이유는 README "이미지 처리 대기열"에 적었다.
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
