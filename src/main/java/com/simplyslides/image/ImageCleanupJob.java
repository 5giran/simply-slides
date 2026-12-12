package com.simplyslides.image;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 실패했거나 올리다 만 덱 이미지를 시간 기준으로 지우는 예약 작업.
 * 둘 다 화면에 보이지 않는데 덱당 이미지 수 상한을 차지한다. 화면이 지우는 것은 패널을 닫을 때의 실패한 이미지뿐이다.
 *
 * - 지우는 것은 덱 이미지 행뿐이다. 저장소를 부르지 않는다(올리다 만 임시 파일은 버킷의 수명 주기 규칙이 지운다).
 *   그래서 이 작업이 기다리는 바깥 호출은 없고, 하는 일은 짧은 DB 문장 몇 개다.
 * - 후보는 트랜잭션 없이 읽고, 삭제는 덱 하나씩 짧은 트랜잭션으로 한다(ImageService.removeStale).
 *   덱 행 잠금을 쥐는 시간이 덱 하나의 슬라이드를 읽고 지우는 동안뿐이라서, 그 덱을 편집 중인 사용자의 저장은 잠깐 기다리고 통과한다.
 * - 서버가 한 대라서 같은 작업이 두 곳에서 돌지 않는다. 여러 대가 되어 겹쳐 돌아도 결과는 같다(지우는 조건이 DELETE 문장에 있다).
 */
@Component
public class ImageCleanupJob {

	private static final Logger log = LoggerFactory.getLogger(ImageCleanupJob.class);

	private final DeckImageRepository deckImages;

	private final ImageService images;

	private final ImageProperties properties;

	ImageCleanupJob(DeckImageRepository deckImages, ImageService images, ImageProperties properties) {
		this.deckImages = deckImages;
		this.images = images;
		this.properties = properties;
	}

	/**
	 * 지운 덱 이미지 수를 돌려준다.
	 * fixedDelay: 앞 실행이 끝난 뒤부터 간격을 센다. 정리가 오래 걸려도 다음 실행과 겹치지 않는다.
	 */
	@Scheduled(fixedDelayString = "${app.image.cleanup.interval}")
	public int run() {
		Instant now = Instant.now();
		ImageProperties.Cleanup cleanup = properties.cleanup();
		int removed = sweep(ImageStatus.FAILED, now.minus(cleanup.failedAfter()))
				// 업로드 URL의 유효 시간이 지나야 "더는 올릴 수 없는" 이미지다. 거기에 여유를 더한다.
				+ sweep(ImageStatus.UPLOADING, now.minus(properties.uploadUrlTtl()).minus(cleanup.uploadingGrace()));
		if (removed > 0) {
			log.info("오래된 덱 이미지 {}건을 지웠다", removed);
		}
		return removed;
	}

	/**
	 * status 상태가 된 지 오래된(before보다 앞선) 덱 이미지를 끝까지 훑는다.
	 * 슬라이드가 쓰고 있어 지우지 못한 행은 다음 실행 때도 후보로 나온다. 매번 앞에서부터 batchSize건만 보면
	 * 그런 행이 쌓였을 때 뒤의 행에 닿지 못하므로, 마지막으로 읽은 행 다음부터 이어서 읽는다.
	 */
	private int sweep(ImageStatus status, Instant before) {
		int batchSize = properties.cleanup().batchSize();
		int removed = 0;
		Instant afterChangedAt = Instant.EPOCH;
		long afterId = 0;
		while (true) {
			List<DeckImage> batch = deckImages.findStale(status, before, afterChangedAt, afterId, Limit.of(batchSize));
			Map<Long, List<Long>> idsByDeck = batch.stream()
				.collect(Collectors.groupingBy(DeckImage::getDeckId,
						Collectors.mapping(DeckImage::getId, Collectors.toList())));
			for (Map.Entry<Long, List<Long>> deck : idsByDeck.entrySet()) {
				removed += removeFromDeck(deck.getKey(), deck.getValue(), status, before);
			}
			if (batch.size() < batchSize) {
				return removed;
			}
			DeckImage last = batch.getLast();
			afterChangedAt = last.getStatusChangedAt();
			afterId = last.getId();
		}
	}

	// 덱 하나가 실패해도(잠금을 오래 기다리다 시간 초과 등) 나머지 덱은 이어서 정리한다. 못 지운 것은 다음 실행 때 다시 후보가 된다.
	private int removeFromDeck(long deckId, List<Long> imageIds, ImageStatus status, Instant before) {
		try {
			return images.removeStale(deckId, imageIds, status, before);
		}
		catch (RuntimeException failed) {
			log.warn("덱 {}의 오래된 이미지 정리 실패. 다음 실행 때 다시 한다", deckId, failed);
			return 0;
		}
	}

}
