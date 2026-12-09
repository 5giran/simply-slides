package com.simplyslides.pdf;

import java.time.Instant;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상태를 바꾸는 문장은 모두 "지금 이 상태일 때만" 바꾸고, 바뀐 행 수(1 또는 0)를 돌려준다.
 * 같은 작업을 두 곳에서 동시에 바꾸려 해도 1을 받는 쪽은 하나뿐이다. 덱이 지워져 행이 사라졌으면 0이고 아무 일도 없다.
 */
public interface PdfExportRepository extends JpaRepository<PdfExport, Long> {

	// 유니크 인덱스(uk_pdf_export_deck_version)로 한 건을 찾는다. "이 버전의 PDF를 만든 적이 있나"의 답이다.
	Optional<PdfExport> findByDeckIdAndDeckVersion(Long deckId, long deckVersion);

	// 이 덱의 작업 한 건. 다른 덱의 작업 ID를 넣으면 찾지 못한다.
	Optional<PdfExport> findByIdAndDeckId(Long id, Long deckId);

	// 처리 스레드가 작업을 집을 때.
	@Transactional
	@Modifying
	@Query("""
			update PdfExport e set e.status = com.simplyslides.pdf.PdfStatus.RENDERING, e.updatedAt = :now
			where e.id = :id and e.status = com.simplyslides.pdf.PdfStatus.QUEUED
			""")
	int markRendering(long id, Instant now);

	@Transactional
	@Modifying
	@Query("""
			update PdfExport e set e.status = com.simplyslides.pdf.PdfStatus.READY, e.fileKey = :fileKey, e.updatedAt = :now
			where e.id = :id and e.status = com.simplyslides.pdf.PdfStatus.RENDERING
			""")
	int markReady(long id, String fileKey, Instant now);

	/**
	 * 끝나지 않은 작업(QUEUED, RENDERING)만 FAILED로 바꾼다.
	 * 한 작업이 두 가지 이유로 실패할 수 있는데(덱이 바뀌어 인쇄용 조회가 거절 → 그래서 렌더링도 실패), 먼저 적힌 이유가 남는다.
	 */
	@Transactional
	@Modifying
	@Query("""
			update PdfExport e set e.status = com.simplyslides.pdf.PdfStatus.FAILED, e.failureReason = :reason, e.updatedAt = :now
			where e.id = :id and e.status in (com.simplyslides.pdf.PdfStatus.QUEUED, com.simplyslides.pdf.PdfStatus.RENDERING)
			""")
	int markFailed(long id, String reason, Instant now);

	/**
	 * 실패한 작업을 다시 대기열에 넣을 수 있게 되돌린다. 같은 버전으로는 행을 하나 더 만들 수 없어서(유니크 키) 같은 행을 다시 쓴다.
	 * 다시 요청이 동시에 둘 와도 1을 받는 쪽 하나만 대기열에 넣는다.
	 */
	@Transactional
	@Modifying
	@Query("""
			update PdfExport e set e.status = com.simplyslides.pdf.PdfStatus.QUEUED, e.failureReason = null, e.updatedAt = :now
			where e.id = :id and e.status = com.simplyslides.pdf.PdfStatus.FAILED
			""")
	int requeue(long id, Instant now);

	// 서버가 시작할 때 한 번 부른다(PdfQueue).
	@Transactional
	@Modifying
	@Query("""
			update PdfExport e set e.status = com.simplyslides.pdf.PdfStatus.FAILED, e.failureReason = :reason, e.updatedAt = :now
			where e.status in (com.simplyslides.pdf.PdfStatus.QUEUED, com.simplyslides.pdf.PdfStatus.RENDERING)
			""")
	int failAllUnfinished(String reason, Instant now);

}
