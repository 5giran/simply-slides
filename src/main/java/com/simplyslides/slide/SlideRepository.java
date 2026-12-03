package com.simplyslides.slide;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SlideRepository extends JpaRepository<Slide, Long> {

	// 덱의 슬라이드 전부를 순서대로. idx_slide_deck_position 인덱스 순서 그대로 읽는다.
	List<Slide> findByDeckIdOrderByPosition(Long deckId);

}
