package com.simplyslides.image;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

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

}
