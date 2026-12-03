package com.simplyslides.deck;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.simplyslides.image.DeckImageRepository;
import com.simplyslides.slide.SlideRepository;

/**
 * 덱 전체(덱 + 슬라이드 + 이미지)를 읽어 응답 모양으로 만든다.
 */
@Service
public class DeckReader {

	private final SlideRepository slideRepository;

	private final DeckImageRepository deckImageRepository;

	private final String imagePublicBaseUrl;

	DeckReader(SlideRepository slideRepository, DeckImageRepository deckImageRepository,
			@Value("${app.image.public-base-url}") String imagePublicBaseUrl) {
		this.slideRepository = slideRepository;
		this.deckImageRepository = deckImageRepository;
		this.imagePublicBaseUrl = imagePublicBaseUrl;
	}

	/** 편집 화면용: 슬라이드 전부와 이 덱의 이미지 전부(처리 중·실패 포함). 덱은 인증 필터가 이미 읽어 왔다. */
	@Transactional(readOnly = true)
	public DeckView readForEdit(Deck deck) {
		List<SlideView> slides = slideRepository.findByDeckIdOrderByPosition(deck.getId())
			.stream()
			.map(SlideView::of)
			.toList();
		List<ImageView> images = deckImageRepository.findByDeckIdOrderById(deck.getId())
			.stream()
			.map(image -> ImageView.of(image, imagePublicBaseUrl))
			.toList();
		return new DeckView(deck.getTitle(), deck.getVersion(), deck.getCreatedAt(), deck.getUpdatedAt(), slides,
				images);
	}

}
