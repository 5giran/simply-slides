package com.simplyslides.image;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DeckImageRepository extends JpaRepository<DeckImage, Long> {

	// 이 덱의 이미지 전부. 올린 순서대로.
	List<DeckImage> findByDeckIdOrderById(Long deckId);

}
