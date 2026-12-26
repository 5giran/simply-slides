package com.simplyslides.urlimport;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * URL에서 내려받는 일을 요청 스레드 밖에서, 이미지 처리 대기열과도 따로 돌린다.
 *
 * 왜 이미지 처리 대기열에 함께 넣지 않나: 내려받을 서버를 사용자가 고른다. 일부러 느리게 답하는 주소 두 개면
 * 이미지 처리 자리(2개)가 모두 묶여서, 그동안 모든 업로드의 처리가 멈춘다. 줄을 나누면 느린 주소가 막는 것은 URL 가져오기뿐이다.
 * 동시에 내려받는 수와 기다리는 수에 상한이 있다. 내려받는 파일은 메모리에 받으므로(하나가 가장 클 때 40MB쯤) 동시 실행 수가 곧 메모리 상한이다.
 * 대기열은 이 서버의 메모리에 있다. 서버가 재시작하면 사라지고, 그 덱 이미지는 시작할 때 FAILED로 정리된다(ImageProcessingQueue).
 */
@Component
public class UrlImportQueue {

	// 스레드 수가 고정이고 대기열 길이가 정해진 스레드 풀. 둘 다 차면 execute가 예외를 던진다.
	private final ThreadPoolExecutor workers;

	UrlImportQueue(UrlImportProperties properties) {
		this.workers = new ThreadPoolExecutor(properties.concurrency(), properties.concurrency(), 0, TimeUnit.SECONDS,
				new ArrayBlockingQueue<>(properties.queueCapacity()),
				Thread.ofPlatform().name("url-import-", 1).factory());
	}

	/** 대기열에 넣는다. 내려받는 것과 기다리는 것이 모두 차 있으면 넣지 않고 false를 돌려준다(기다리게 하지 않는다). */
	public boolean submit(Runnable download) {
		try {
			workers.execute(download);
			return true;
		}
		catch (RejectedExecutionException full) {
			return false;
		}
	}

	@PreDestroy
	void shutdown() {
		workers.shutdownNow();
	}

}
