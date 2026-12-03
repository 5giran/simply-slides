package com.simplyslides.image;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DeckImageRepository extends JpaRepository<DeckImage, Long> {

	// 이 덱의 이미지 전부. 올린 순서대로.
	List<DeckImage> findByDeckIdOrderById(Long deckId);

	// 주어진 ID 중 이 덱의 이미지가 몇 개인가. 슬라이드가 다른 덱의 이미지를 가리키는지 확인할 때 쓴다.
	long countByDeckIdAndIdIn(Long deckId, Collection<Long> ids);

}
