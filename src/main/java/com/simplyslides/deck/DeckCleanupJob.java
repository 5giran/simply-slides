package com.simplyslides.deck;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 오래 쓰이지 않은 덱을 지우는 예약 작업. 로그인이 없어서 덱의 주인을 모르고, 주인이 지워 주기를 기다리면 쌓이기만 한다.
 * 지운 덱은 되돌릴 수 없고 지우기 전에 알릴 방법도 없다. 그래서 잘못 지우지 않는 쪽으로 여러 겹을 뒀다.
 *
 * - 기준은 마지막으로 쓰인 시각이다(수정만이 아니라 공유 조회도 쓰임이다, DeckUsageRecorder).
 *   그 시각은 하루에 한 번만 기록되어 실제보다 하루까지 늦을 수 있다. 그래서 기간에 기록 간격을 더한 뒤에 지운다.
 * - 후보는 트랜잭션 없이 읽고, 덱 하나를 DELETE 문장 하나(= 트랜잭션 하나)로 지운다. 문장이 "지금도 오래됐는가"를 다시 확인한다.
 *   후보를 읽은 뒤에 누가 그 덱을 열었으면 지우지 않는다.
 * - 한 번 실행은 상한(batchSize)까지만 지운다. 부하를 묶고, 시계가 틀리거나 조건에 버그가 있을 때 한 번에 잃는 양도 묶는다.
 * - 설정(app.deck.cleanup.enabled)으로 켰을 때만 지운다. 기본값은 꺼짐이다.
 *
 * 지우는 것은 DB 행뿐이다(슬라이드, 덱 이미지, PDF 작업은 FK의 ON DELETE CASCADE). 저장소를 부르지 않는다.
 * 남은 파일은 "주인이 없어진 파일"을 찾는 정리가 따로 지운다(ImageFileCleanupJob, PdfFileCleanupJob).
 */
@Component
public class DeckCleanupJob {

	private static final Logger log = LoggerFactory.getLogger(DeckCleanupJob.class);

	private final DeckRepository decks;

	private final DeckProperties properties;

	DeckCleanupJob(DeckRepository decks, DeckProperties properties) {
		this.decks = decks;
		this.properties = properties;
	}

	/**
	 * 지운 덱 수를 돌려준다.
	 * fixedDelay: 앞 실행이 끝난 뒤부터 간격을 센다(겹쳐 돌지 않는다).
	 * initialDelay: 서버가 뜨자마자 지우지 않고 한 간격 뒤에 처음 돈다. 배포 직후는 문제가 있으면 되돌리는 시간이다.
	 */
	@Scheduled(fixedDelayString = "${app.deck.cleanup.interval}", initialDelayString = "${app.deck.cleanup.interval}")
	public int run() {
		DeckProperties.Cleanup cleanup = properties.cleanup();
		if (!cleanup.enabled()) {
			return 0;
		}
		// 기록된 시각은 실제보다 기록 간격만큼 이를 수 있다. 그만큼 더 기다려서, 실제로 쓰인 지 unusedAfter가 안 된 덱을 지우지 않는다.
		Instant before = Instant.now().minus(cleanup.unusedAfter()).minus(properties.usageRecordInterval());
		int removed = 0;
		for (Deck deck : decks.findUnusedSince(before, Limit.of(cleanup.batchSize()))) {
			removed += remove(deck, before);
		}
		if (removed > 0) {
			log.info("오래 쓰이지 않은 덱 {}개를 지웠다", removed);
		}
		return removed;
	}

	// 덱 하나가 실패해도(잠금을 오래 기다리다 시간 초과 등) 나머지 덱은 이어서 지운다. 못 지운 덱은 다음 실행 때 다시 후보가 된다.
	private int remove(Deck deck, Instant before) {
		try {
			int deleted = decks.deleteIfUnusedSince(deck.getId(), before);
			if (deleted == 1) {
				// 되돌릴 수 없는 삭제라서 덱마다 한 줄을 남긴다. 제목과 토큰 해시는 남기지 않는다.
				log.info("덱 {} 삭제: 마지막 사용 {}, 만든 시각 {}", deck.getId(), deck.getLastUsedAt(), deck.getCreatedAt());
			}
			return deleted;
		}
		catch (RuntimeException failed) {
			log.warn("덱 {} 정리 실패. 다음 실행 때 다시 한다", deck.getId(), failed);
			return 0;
		}
	}

}
