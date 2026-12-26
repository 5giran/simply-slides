package com.simplyslides.pdf;

import java.util.HashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.simplyslides.deck.DeckRepository;

/**
 * 덱이 없어진 PDF 파일을 저장소에서 지우는 예약 작업.
 * 덱이 지워지면(사용자가 지웠든 예약 정리가 지웠든) PDF 작업 행은 FK로 함께 지워지고, 저장소의 파일만 남는다.
 * 어느 파일이 남았는지 DB에는 기록이 없다. 그래서 DB가 아니라 저장소를 읽는다: 파일 이름(pdfs/{덱 ID}/{덱 버전}.pdf)의 덱 ID로 덱이 있는지 본다.
 *
 * - 한 번 실행에 batchSize개만 읽는다. 다음 실행은 읽던 곳 다음부터 읽고, 끝까지 읽으면 처음으로 돌아간다.
 *   파일이 얼마나 쌓여 있든 한 번의 일이 묶여 있고, 여러 번에 걸쳐 전체를 훑는다.
 * - 읽던 곳은 메모리에만 둔다. 서버가 다시 뜨면 처음부터 읽을 뿐이라 저장할 필요가 없다. 예약 스레드 하나만 이 값을 쓴다.
 * - "덱이 없다"는 판단은 뒤집히지 않는다. 덱 ID는 다시 쓰이지 않고(AUTO_INCREMENT), PDF 파일은 덱이 생긴 뒤에만 만들어진다.
 *   그래서 확인과 삭제 사이에 잠금이 필요 없다. 확인할 때 살아 있던 덱이 그 뒤에 지워지면 다음에 훑을 때 지운다.
 * - 이름이 우리 모양이 아닌 파일은 주인을 알 수 없으므로 지우지 않는다.
 * - 살아 있는 덱의 예전 버전 PDF는 지우지 않는다(이 작업의 범위가 아니다).
 * - 설정(app.pdf.file-cleanup.enabled)으로 켰을 때만 지운다. 기본값은 꺼짐이다.
 */
@Component
public class PdfFileCleanupJob {

	private static final Logger log = LoggerFactory.getLogger(PdfFileCleanupJob.class);

	private final PdfStorage storage;

	private final DeckRepository decks;

	private final PdfFileCleanupProperties properties;

	// 마지막으로 읽은 키. 없으면 처음부터 읽는다.
	private @Nullable String cursor;

	PdfFileCleanupJob(PdfStorage storage, DeckRepository decks, PdfFileCleanupProperties properties) {
		this.storage = storage;
		this.decks = decks;
		this.properties = properties;
	}

	/** 지운 파일 수를 돌려준다. */
	@Scheduled(fixedDelayString = "${app.pdf.file-cleanup.interval}",
			initialDelayString = "${app.pdf.file-cleanup.interval}")
	public int run() {
		if (!properties.enabled()) {
			return 0;
		}
		long startedAt = System.nanoTime();
		int removed = 0;
		try {
			List<String> keys = storage.listKeys(cursor, properties.batchSize());
			Set<Long> living = livingDecks(keys);
			for (String key : keys) {
				if (System.nanoTime() - startedAt > properties.maxRunTime().toNanos()) {
					// 읽던 곳을 옮기지 않고 끝낸다. 다음 실행이 같은 곳부터 다시 읽는다(이미 지운 파일은 목록에 없다).
					log.warn("PDF 파일 정리가 {}초를 넘어 멈춤. 남은 것은 다음 실행 때 지운다", properties.maxRunTime().toSeconds());
					return removed;
				}
				OptionalLong deckId = PdfStorage.deckIdOf(key);
				if (deckId.isPresent() && !living.contains(deckId.getAsLong())) {
					storage.delete(key);
					removed++;
				}
			}
			// 상한보다 적게 왔으면 끝까지 읽은 것이다. 다음 실행은 처음부터 읽는다.
			cursor = keys.size() < properties.batchSize() ? null : keys.getLast();
		}
		catch (RuntimeException failed) {
			// 저장소나 DB가 안 되면 그 실행을 멈춘다. 읽던 곳을 옮기지 않았으므로 다음 실행이 같은 곳부터 다시 한다.
			log.warn("PDF 파일 정리 실패. 다음 실행 때 다시 한다", failed);
		}
		finally {
			if (removed > 0) {
				log.info("덱이 없어진 PDF 파일 {}개를 지웠다", removed);
			}
		}
		return removed;
	}

	// 읽은 파일들의 덱이 지금 있는지 쿼리 한 번으로 본다(파일마다 묻지 않는다).
	private Set<Long> livingDecks(List<String> keys) {
		Set<Long> deckIds = new HashSet<>();
		for (String key : keys) {
			PdfStorage.deckIdOf(key).ifPresent(deckIds::add);
		}
		return deckIds.isEmpty() ? Set.of() : new HashSet<>(decks.findExistingIds(deckIds));
	}

}
