package com.simplyslides.slide;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.deck.DeckVersionUpdater;
import com.simplyslides.image.DeckImageRepository;

import tools.jackson.databind.JsonNode;

/**
 * 슬라이드를 바꾸는 요청. 모든 메서드가 같은 순서를 따른다.
 * 1) 내용 검증(DB 없이) → 2) 덱 버전 올리기(여기서 덱 행 잠금. 버전이 다르면 412) → 3) 실제 변경.
 * 3에서 규칙 위반으로 예외가 나면 트랜잭션이 통째로 취소되어 버전도 오르지 않는다.
 */
@Service
public class SlideService {

	// 덱당 슬라이드 수 상한(표지 포함). 순서 변경 때 밀어야 하는 행 수도 이 값으로 묶인다.
	public static final int MAX_SLIDES_PER_DECK = 100;

	/** 바뀐 슬라이드와 새 덱 버전. */
	public record SlideChange(Slide slide, long deckVersion) {
	}

	/** 순서 변경 뒤 덱 전체의 순서와 새 덱 버전. */
	public record SlideOrderChange(List<SlideOrder> order, long deckVersion) {
	}

	private final SlideRepository slideRepository;

	private final DeckImageRepository deckImageRepository;

	private final DeckVersionUpdater deckVersionUpdater;

	SlideService(SlideRepository slideRepository, DeckImageRepository deckImageRepository,
			DeckVersionUpdater deckVersionUpdater) {
		this.slideRepository = slideRepository;
		this.deckImageRepository = deckImageRepository;
		this.deckVersionUpdater = deckVersionUpdater;
	}

	/** 새 슬라이드를 position 자리에 끼워 넣는다. 생략하면 뒷표지 바로 앞이다. */
	@Transactional
	public SlideChange add(long deckId, long expectedVersion, Layout layout, JsonNode rawContent,
			@Nullable Integer position) {
		if (layout.isCover()) {
			throw new ApiException(ErrorCode.COVER_SLIDE_LOCKED, "표지는 덱마다 하나씩 고정이라 새로 만들 수 없습니다.");
		}
		SlideContent content = SlideContents.parse(layout, rawContent);
		String json = SlideContents.toJson(content);

		long newVersion = deckVersionUpdater.increase(deckId, expectedVersion);
		requireImagesOfDeck(deckId, content);
		int count = slideRepository.countByDeckId(deckId);
		if (count >= MAX_SLIDES_PER_DECK) {
			throw new ApiException(ErrorCode.DECK_LIMIT_EXCEEDED,
					"슬라이드는 덱 하나에 %d장까지입니다.".formatted(MAX_SLIDES_PER_DECK));
		}
		int backCoverPosition = count - 1;
		int target = position != null ? position : backCoverPosition;
		// 넣을 수 있는 자리는 앞표지 뒤(1)부터 지금 뒷표지 자리까지다. 뒷표지 자리에 넣으면 뒷표지가 한 칸 밀려 계속 마지막이다.
		if (target < 1 || target > backCoverPosition) {
			throw new ApiException(ErrorCode.COVER_SLIDE_LOCKED, "앞표지 앞이나 뒷표지 뒤에는 넣을 수 없습니다.");
		}
		slideRepository.shiftPositions(deckId, target, backCoverPosition, +1);
		Slide slide = slideRepository.save(new Slide(deckId, target, layout, json));
		return new SlideChange(slide, newVersion);
	}

	/** 레이아웃과 내용을 통째로 바꾼다. 바뀐 레이아웃의 규칙으로만 검증한다. */
	@Transactional
	public SlideChange replace(long deckId, long expectedVersion, long slideId, Layout layout,
			JsonNode rawContent) {
		SlideContent content = SlideContents.parse(layout, rawContent);
		String json = SlideContents.toJson(content);

		long newVersion = deckVersionUpdater.increase(deckId, expectedVersion);
		Slide slide = find(deckId, slideId);
		// 표지는 내용만 고칠 수 있다. 표지를 다른 레이아웃으로, 다른 슬라이드를 표지로 바꿀 수 없다.
		if ((slide.getLayout().isCover() || layout.isCover()) && slide.getLayout() != layout) {
			throw new ApiException(ErrorCode.COVER_SLIDE_LOCKED, "표지의 레이아웃은 바꿀 수 없습니다.");
		}
		requireImagesOfDeck(deckId, content);
		slide.replace(layout, json);
		return new SlideChange(slide, newVersion);
	}

	/** 슬라이드를 지우고 뒤의 슬라이드를 한 칸씩 당긴다. 새 덱 버전을 돌려준다. */
	@Transactional
	public long delete(long deckId, long expectedVersion, long slideId) {
		long newVersion = deckVersionUpdater.increase(deckId, expectedVersion);
		Slide slide = find(deckId, slideId);
		if (slide.getLayout().isCover()) {
			throw new ApiException(ErrorCode.COVER_SLIDE_LOCKED, "앞표지와 뒷표지는 지울 수 없습니다.");
		}
		int position = slide.getPosition();
		int lastPosition = slideRepository.countByDeckId(deckId) - 1;
		slideRepository.delete(slide);
		slideRepository.shiftPositions(deckId, position + 1, lastPosition, -1);
		return newVersion;
	}

	/**
	 * 슬라이드를 target 자리로 옮긴다. 사이에 있는 슬라이드를 한 칸씩 밀어 자리를 만든 뒤 옮긴다.
	 * 예) [앞, A, B, C, 뒤]에서 C(3)를 1로: 1~2번(A, B)을 +1 → C를 1로 → [앞, C, A, B, 뒤]
	 * UPDATE 두 문장이 한 트랜잭션이고, 그 전에 덱 버전을 올리며 덱 행을 잠갔다.
	 * 같은 버전으로 동시에 들어온 다른 순서 변경은 그 잠금에서 기다리다가 412를 받는다.
	 */
	@Transactional
	public SlideOrderChange move(long deckId, long expectedVersion, long slideId, int target) {
		long newVersion = deckVersionUpdater.increase(deckId, expectedVersion);
		Slide slide = find(deckId, slideId);
		if (slide.getLayout().isCover()) {
			throw new ApiException(ErrorCode.COVER_SLIDE_LOCKED, "앞표지와 뒷표지는 옮길 수 없습니다.");
		}
		int backCoverPosition = slideRepository.countByDeckId(deckId) - 1;
		if (target < 1 || target >= backCoverPosition) {
			throw new ApiException(ErrorCode.COVER_SLIDE_LOCKED, "앞표지나 뒷표지 자리로는 옮길 수 없습니다.");
		}
		int from = slide.getPosition();
		if (target < from) {
			// 앞으로 옮긴다: [target, from-1]을 뒤로 한 칸씩.
			slideRepository.shiftPositions(deckId, target, from - 1, +1);
		}
		else if (target > from) {
			// 뒤로 옮긴다: [from+1, target]을 앞으로 한 칸씩.
			slideRepository.shiftPositions(deckId, from + 1, target, -1);
		}
		slideRepository.updatePosition(slideId, target);
		return new SlideOrderChange(slideRepository.findOrderByDeckId(deckId), newVersion);
	}

	/** 이 덱의 슬라이드 하나를 읽는다. 없거나 다른 덱의 것이면 404다. */
	@Transactional(readOnly = true)
	public Slide get(long deckId, long slideId) {
		return find(deckId, slideId);
	}

	private Slide find(long deckId, long slideId) {
		return slideRepository.findByIdAndDeckId(slideId, deckId)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "슬라이드를 찾을 수 없습니다."));
	}

	// 내용이 가리키는 이미지가 모두 이 덱의 것인지 쿼리 한 번으로 확인한다. DB는 JSON 안의 ID를 검사해 주지 못한다.
	private void requireImagesOfDeck(long deckId, SlideContent content) {
		Set<Long> imageIds = content.imageSlots()
			.stream()
			.map(ImageSlot::imageId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());
		if (imageIds.isEmpty()) {
			return;
		}
		if (deckImageRepository.countByDeckIdAndIdIn(deckId, imageIds) != imageIds.size()) {
			throw new ApiException(ErrorCode.INVALID_IMAGE_REFERENCE, "이 덱에 없는 이미지를 가리키고 있습니다.");
		}
	}

}
