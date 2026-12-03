package com.simplyslides.slide;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface SlideRepository extends JpaRepository<Slide, Long> {

	// 덱의 슬라이드 전부를 순서대로. idx_slide_deck_position 인덱스 순서 그대로 읽는다.
	List<Slide> findByDeckIdOrderByPosition(Long deckId);

	// 덱 ID를 함께 걸어서, 다른 덱의 슬라이드 ID를 넣어도 찾지 못하게 한다.
	Optional<Slide> findByIdAndDeckId(Long id, Long deckId);

	int countByDeckId(Long deckId);

	/**
	 * 구간 [from, to]의 슬라이드를 delta(+1 또는 -1)만큼 한 번에 민다. 끼워 넣기·삭제·순서 변경이 모두 이 한 문장을 쓴다.
	 * 호출하는 쪽이 먼저 덱 버전을 올려(덱 행 잠금) 같은 덱의 다른 변경이 끼어들지 못하게 해 둔 상태여야 한다.
	 * flush: 아직 DB에 보내지 않은 변경을 먼저 보낸다. clear: JPA가 기억하던 슬라이드 객체를 버린다(순서가 바뀌어 낡았으므로).
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update Slide s set s.position = s.position + :delta where s.deckId = :deckId and s.position between :from and :to")
	int shiftPositions(long deckId, int from, int to, int delta);

	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update Slide s set s.position = :position where s.id = :id")
	int updatePosition(long id, int position);

	// 순서 목록만 읽는다. 내용(JSON)은 가져오지 않는다.
	@Query("select new com.simplyslides.slide.SlideOrder(s.id, s.position) from Slide s where s.deckId = :deckId order by s.position")
	List<SlideOrder> findOrderByDeckId(long deckId);

}
