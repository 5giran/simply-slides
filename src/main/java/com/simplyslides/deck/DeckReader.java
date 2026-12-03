package com.simplyslides.deck;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.simplyslides.auth.Tokens;
import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.image.DeckImageRepository;
import com.simplyslides.slide.ImageSlot;
import com.simplyslides.slide.Slide;
import com.simplyslides.slide.SlideContents;
import com.simplyslides.slide.SlideRepository;

/**
 * 덱 전체(덱 + 슬라이드 + 이미지)를 읽어 응답 모양으로 만든다.
 */
@Service
public class DeckReader {

	private final DeckRepository deckRepository;

	private final SlideRepository slideRepository;

	private final DeckImageRepository deckImageRepository;

	private final String imagePublicBaseUrl;

	DeckReader(DeckRepository deckRepository, SlideRepository slideRepository,
			DeckImageRepository deckImageRepository,
			@Value("${app.image.public-base-url}") String imagePublicBaseUrl) {
		this.deckRepository = deckRepository;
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

	/**
	 * 공유 토큰으로 덱을 찾는다. 틀린 토큰은 401이 아니라 404다.
	 * 공유 링크는 "있거나 없거나"다. 권한 오류로 답하면 토큰 형식이 맞는지 같은 힌트를 줄 수 있다.
	 */
	@Transactional(readOnly = true)
	public SharedDeckHead findShared(String shareToken) {
		return deckRepository.findSharedHead(Tokens.sha256Hex(shareToken))
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "발표자료를 찾을 수 없습니다."));
	}

	/** 공유 화면용: 슬라이드 전부와 슬라이드가 쓰는 이미지. */
	@Transactional(readOnly = true)
	public SharedDeckView readForShare(SharedDeckHead deck) {
		List<Slide> slides = slideRepository.findByDeckIdOrderByPosition(deck.id());
		// 슬라이드마다 내용이 가리키는 이미지를 읽는다.
		Map<Long, ImageView> images = new TreeMap<>();
		for (Slide slide : slides) {
			for (ImageSlot slot : SlideContents.fromJson(slide.getLayout(), slide.getContent()).imageSlots()) {
				deckImageRepository.findById(slot.imageId())
					.ifPresent(image -> images.put(image.getId(), ImageView.of(image, imagePublicBaseUrl)));
			}
		}
		return new SharedDeckView(deck.title(), slides.stream().map(SlideView::of).toList(),
				new ArrayList<>(images.values()));
	}

}
