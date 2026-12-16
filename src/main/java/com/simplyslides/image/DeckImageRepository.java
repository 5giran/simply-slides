package com.simplyslides.image;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface DeckImageRepository extends JpaRepository<DeckImage, Long> {

	/**
	 * 이 덱의 이미지 전부와 각 이미지의 파일을 쿼리 한 번(조인)으로 읽는다. 올린 순서대로.
	 * join fetch: 연결된 파일을 같은 쿼리로 함께 가져온다. 없으면 이미지마다 파일을 읽는 쿼리가 따로 나간다(N+1).
	 * left: 처리 전이라 파일이 없는 이미지도 빠지지 않는다.
	 */
	@Query("select i from DeckImage i left join fetch i.imageFile where i.deckId = :deckId order by i.id")
	List<DeckImage> findWithFileByDeckId(long deckId);

	// 주어진 ID 중 이 덱의 이미지가 몇 개인가. 슬라이드가 다른 덱의 이미지를 가리키는지 확인할 때 쓴다.
	long countByDeckIdAndIdIn(Long deckId, Collection<Long> ids);

	// 이 덱의 이미지 한 건과 파일. 다른 덱의 ID를 넣으면 찾지 못한다.
	@Query("select i from DeckImage i left join fetch i.imageFile where i.id = :id and i.deckId = :deckId")
	Optional<DeckImage> findWithFileByIdAndDeckId(long id, long deckId);

	// 이 덱이 이 파일을 이미 쓰고 있는가(uk_deck_image_deck_file). 같은 덱에 같은 사진을 다시 올렸을 때 먼저 있던 행을 찾는다.
	Optional<DeckImage> findByDeckIdAndImageFile(Long deckId, ImageFile imageFile);

	// PDF 요청 때 "처리 중인 이미지가 있나"를 본다. idx_deck_image_deck_status의 두 칸을 그대로 쓴다.
	boolean existsByDeckIdAndStatus(Long deckId, ImageStatus status);

	// 덱당 이미지 수 상한을 볼 때 쓴다. 상태와 무관하게 센다(idx_deck_image_deck_status의 앞 칸).
	long countByDeckId(Long deckId);

	/**
	 * UPLOADING일 때만 PROCESSING으로 바꾼다. 바뀐 행 수(1 또는 0)를 돌려준다.
	 * 완료 알림이 두 번 와도 1을 받는 쪽은 하나뿐이라서, 같은 이미지가 대기열에 두 번 들어가지 않는다.
	 */
	@Transactional
	@Modifying
	@Query("""
			update DeckImage i set i.status = com.simplyslides.image.ImageStatus.PROCESSING, i.statusChangedAt = :now
			where i.id = :id and i.status = com.simplyslides.image.ImageStatus.UPLOADING
			""")
	int markProcessing(long id, Instant now);

	// 대기열이 차서 받지 못한 이미지를 되돌린다. 화면이 잠시 뒤 같은 완료 알림을 다시 보낼 수 있다.
	@Transactional
	@Modifying
	@Query("""
			update DeckImage i set i.status = com.simplyslides.image.ImageStatus.UPLOADING, i.statusChangedAt = :now
			where i.id = :id and i.status = com.simplyslides.image.ImageStatus.PROCESSING
			""")
	int revertToUploading(long id, Instant now);

	// 아래 두 문장도 "PROCESSING일 때만" 바꾼다. 덱이 그 사이 지워졌거나 이미 끝난 이미지면 0행이고 아무 일도 없다.
	// 이 덱이 같은 파일을 이미 쓰고 있으면 유니크 키(deck_id, image_file_id)에 걸려 예외가 난다(ImageProcessor가 받는다).
	@Transactional
	@Modifying
	@Query("""
			update DeckImage i set i.imageFile = :file, i.status = com.simplyslides.image.ImageStatus.READY, i.statusChangedAt = :now
			where i.id = :id and i.status = com.simplyslides.image.ImageStatus.PROCESSING
			""")
	int markReady(long id, ImageFile file, Instant now);

	@Transactional
	@Modifying
	@Query("""
			update DeckImage i set i.status = com.simplyslides.image.ImageStatus.FAILED, i.failureReason = :reason, i.statusChangedAt = :now
			where i.id = :id and i.status = com.simplyslides.image.ImageStatus.PROCESSING
			""")
	int markFailed(long id, @Nullable String reason, Instant now);

	// 같은 덱의 먼저 있던 이미지로 합쳐진 행을 지운다.
	@Transactional
	@Modifying
	@Query("delete from DeckImage i where i.id = :id and i.status = com.simplyslides.image.ImageStatus.PROCESSING")
	int deleteProcessing(long id);

	// 지울 이미지가 이 덱의 것인지 본다. 다른 덱의 ID를 넣으면 없는 것으로 본다.
	boolean existsByIdAndDeckId(Long id, Long deckId);

	/**
	 * 사용자가 지우는 이미지. 처리 중(PROCESSING)이 아닐 때만 지운다. 지운 행 수(1 또는 0)를 돌려준다.
	 * "처리 중인지 확인 → 삭제" 두 단계로 나누면 그 사이에 완료 알림이 와서 처리가 시작될 수 있다. 조건을 DELETE 한 문장에 담는다.
	 * 처리 스레드는 PROCESSING인 행만 바꾸므로(markReady, markFailed), 여기서 지운 행을 처리 결과가 되살리는 일도 없다.
	 */
	@Modifying
	@Query("""
			delete from DeckImage i
			where i.id = :id and i.deckId = :deckId and i.status <> com.simplyslides.image.ImageStatus.PROCESSING
			""")
	int deleteUnlessProcessing(long id, long deckId);

	/**
	 * 예약 정리가 지울 후보: 이 상태가 된 지 오래된(before보다 앞선) 덱 이미지를 오래된 순으로 limit건.
	 * idx_deck_image_status_changed(status, status_changed_at)의 순서 그대로 읽는다. 대상이 아닌 행(대부분인 READY)은 읽지 않는다.
	 * 다음 묶음은 앞 묶음의 마지막 행 다음부터 읽는다(afterChangedAt, afterId). 몇 번째부터(OFFSET)로 세지 않는 이유:
	 * 앞 묶음에서 지운 만큼 뒤의 행이 당겨져서 건너뛰는 행이 생긴다. 시각이 같은 행이 여럿일 수 있어 ID까지 함께 비교한다.
	 */
	@Query("""
			select i from DeckImage i
			where i.status = :status and i.statusChangedAt < :before
				and (i.statusChangedAt > :afterChangedAt or (i.statusChangedAt = :afterChangedAt and i.id > :afterId))
			order by i.statusChangedAt, i.id
			""")
	List<DeckImage> findStale(ImageStatus status, Instant before, Instant afterChangedAt, long afterId, Limit limit);

	/**
	 * 후보 중 지금도 조건에 맞는 것만 지운다. 지운 행 수를 돌려준다.
	 * 후보를 읽은 뒤에 상태가 바뀌었을 수 있다(완료 알림이 와서 PROCESSING이 됐거나, 대기열이 차서 UPLOADING으로 돌아오며 시각이 새로 찍혔다).
	 * 그래서 ID만으로 지우지 않고 "이 상태가 된 지 오래됐다"는 조건을 DELETE 문장에 다시 담는다.
	 */
	@Modifying
	@Query("""
			delete from DeckImage i
			where i.deckId = :deckId and i.id in :ids and i.status = :status and i.statusChangedAt < :before
			""")
	int deleteStale(long deckId, Collection<Long> ids, ImageStatus status, Instant before);

	// 서버가 시작할 때 한 번 부른다(ImageProcessingQueue).
	@Transactional
	@Modifying
	@Query("""
			update DeckImage i set i.status = com.simplyslides.image.ImageStatus.FAILED, i.failureReason = :reason, i.statusChangedAt = :now
			where i.status = com.simplyslides.image.ImageStatus.PROCESSING
			""")
	int failAllProcessing(String reason, Instant now);

}
