package com.simplyslides.deck;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.simplyslides.auth.Tokens;
import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.image.DeckImage;
import com.simplyslides.image.DeckImageRepository;
import com.simplyslides.image.ImageView;
import com.simplyslides.slide.ImageSlot;
import com.simplyslides.slide.Slide;
import com.simplyslides.slide.SlideContents;
import com.simplyslides.slide.SlideRepository;

/**
 * 덱 전체(덱 + 슬라이드 + 이미지)를 읽어 응답 모양으로 만든다.
 * 편집 조회와 공유 조회 모두 슬라이드 수와 무관하게 쿼리 3개다(DeckQueryCountTests가 확인한다).
 * 1) 토큰 해시로 덱 한 건 2) 덱의 슬라이드 전부 3) 덱의 이미지 전부 + 파일(조인)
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
		List<ImageView> images = deckImageRepository.findWithFileByDeckId(deck.getId())
			.stream()
			.map(image -> ImageView.of(image, imagePublicBaseUrl))
			.toList();
		return new DeckView(deck.getTitle(), deck.getTheme(), deck.getVersion(), deck.getCreatedAt(),
				deck.getUpdatedAt(), slides, images);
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

	/**
	 * 공유 화면용: 슬라이드 전부와 슬라이드가 쓰는 이미지.
	 */
	@Transactional(readOnly = true)
	public SharedDeckView readForShare(SharedDeckHead deck) {
		return sharedView(deck.id(), deck.title(), deck.theme(), image -> ImageView.of(image, imagePublicBaseUrl));
	}

	/**
	 * PDF 인쇄 화면용: 공유 조회와 같은 내용이고, 이미지 주소는 크기 하나(imageWidth 이하에서 가장 큰 것)만 준다.
	 * 덱의 버전이 expectedVersion일 때만 읽는다. 덱이 없거나 버전이 다르면 비어 있다.
	 * 쿼리는 3개로 고정이다: 덱 한 건(ID), 슬라이드 전부, 이미지 전부 + 파일.
	 * 세 쿼리가 한 트랜잭션이라 같은 시점의 데이터를 본다(MySQL 기본 격리 수준 REPEATABLE READ는 트랜잭션의 첫 읽기 시점으로 고정된다).
	 * 그래서 버전을 확인한 뒤 슬라이드를 읽는 사이에 덱이 바뀌어도, 읽은 슬라이드는 확인한 버전의 것이다.
	 */
	@Transactional(readOnly = true)
	public Optional<SharedDeckView> readForPrint(long deckId, long expectedVersion, String imageBaseUrl,
			int imageWidth) {
		return deckRepository.findById(deckId)
			.filter(deck -> deck.getVersion() == expectedVersion)
			.map(deck -> sharedView(deckId, deck.getTitle(), deck.getTheme(),
					image -> ImageView.forPrint(image, imageBaseUrl, imageWidth)));
	}

	// 이미지는 슬라이드마다 읽지 않고 덱 기준으로 한 번에 읽어 메모리에서 맞춘다(덱당 이미지 상한이 있어 양이 묶여 있다).
	private SharedDeckView sharedView(long deckId, String title, Theme theme,
			Function<DeckImage, ImageView> toView) {
		List<Slide> slides = slideRepository.findByDeckIdOrderByPosition(deckId);
		Set<Long> usedImageIds = slides.stream()
			.flatMap(slide -> SlideContents.fromJson(slide.getLayout(), slide.getContent()).imageSlots().stream())
			.map(ImageSlot::imageId)
			.collect(Collectors.toSet());
		// 올리기만 하고 슬라이드에 쓰지 않은 이미지는 공유 화면에 내보내지 않는다.
		List<ImageView> images = deckImageRepository.findWithFileByDeckId(deckId)
			.stream()
			.filter(image -> usedImageIds.contains(image.getId()))
			.map(toView)
			.toList();
		return new SharedDeckView(title, theme, slides.stream().map(SlideView::of).toList(), images);
	}

}
