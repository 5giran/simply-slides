package com.simplyslides.deck;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.simplyslides.auth.Tokens;
import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.slide.Layout;
import com.simplyslides.slide.Slide;
import com.simplyslides.slide.SlideContent;
import com.simplyslides.slide.SlideContents;
import com.simplyslides.slide.SlideRepository;

@Service
public class DeckService {

	// 뒷표지의 마무리 문장은 필수 칸이라서 새 덱에는 기본 문장을 넣어 둔다.
	static final String DEFAULT_CLOSING_MESSAGE = "감사합니다";

	/** 덱 제목의 최대 글자 수. DB 칸(deck.title VARCHAR(200))의 크기와 같다. */
	public static final int MAX_TITLE_CHARS = 200;

	/** 덱을 만든 직후 한 번만 내려가는 응답. 토큰 원문은 이 뒤로 서버 어디에도 없다. */
	public record CreatedDeck(String editToken, String shareToken, DeckView deck) {
	}

	/** 덱을 만들 때 표지 사이에 함께 넣는 본문 장. 내용은 레이아웃 규칙을 이미 통과한 것이어야 한다(메모 초안: DraftOutput). */
	public record BodySlide(Layout layout, SlideContent content) {
	}

	private final DeckRepository deckRepository;

	private final SlideRepository slideRepository;

	private final DeckVersionUpdater deckVersionUpdater;

	DeckService(DeckRepository deckRepository, SlideRepository slideRepository,
			DeckVersionUpdater deckVersionUpdater) {
		this.deckRepository = deckRepository;
		this.slideRepository = slideRepository;
		this.deckVersionUpdater = deckVersionUpdater;
	}

	/** 덱과 앞·뒤표지를 한 트랜잭션에서 만든다. 표지 없는 덱이 남지 않는다. */
	@Transactional
	public CreatedDeck create(String title, String coverTitle) {
		return create(title, coverTitle, List.of());
	}

	/**
	 * 덱, 앞·뒤표지, 그 사이의 본문 장을 한 트랜잭션에서 만든다(메모 초안). 순서는 앞표지 0, 본문 1부터, 뒷표지가 마지막이다.
	 * 중간에 실패하면 덱도 장도 남지 않는다.
	 */
	@Transactional
	public CreatedDeck create(String title, String coverTitle, List<BodySlide> body) {
		String editToken = Tokens.generate();
		String shareToken = Tokens.generate();
		Deck deck = deckRepository
			.save(new Deck(title, Tokens.sha256Hex(editToken), Tokens.sha256Hex(shareToken), Instant.now()));

		List<SlideView> slides = new ArrayList<>();
		slides.add(SlideView.of(slideRepository.save(new Slide(deck.getId(), 0, Layout.FRONT_COVER,
				SlideContents.toJson(new SlideContent.FrontCover(coverTitle, null, null))))));
		for (BodySlide slide : body) {
			slides.add(SlideView.of(slideRepository
				.save(new Slide(deck.getId(), slides.size(), slide.layout(), SlideContents.toJson(slide.content())))));
		}
		slides.add(SlideView.of(slideRepository.save(new Slide(deck.getId(), slides.size(), Layout.BACK_COVER,
				SlideContents.toJson(new SlideContent.BackCover(DEFAULT_CLOSING_MESSAGE, null, null))))));

		DeckView view = new DeckView(deck.getTitle(), deck.getTheme(), deck.getVersion(), deck.getCreatedAt(),
				deck.getUpdatedAt(), slides, List.of());
		return new CreatedDeck(editToken, shareToken, view);
	}

	/**
	 * 덱의 제목과 테마 가운데 받은 것만 바꾸고(null이면 그대로 둔다) 새 버전을 돌려준다.
	 * 테마만 바꿔도 버전이 오른다. 버전이 공유 조회의 ETag이고 PDF의 캐시 키라서,
	 * 열려 있는 공유 화면이 다음 조회에서 새 테마를 받고 예전 테마로 만든 PDF가 다시 나가지 않는다.
	 */
	@Transactional
	public long update(long deckId, long expectedVersion, @Nullable String title, @Nullable Theme theme) {
		// 버전 올리기가 먼저다. 버전이 다르면 여기서 412로 끝나고 아래 UPDATE는 실행되지 않는다.
		long newVersion = deckVersionUpdater.increase(deckId, expectedVersion);
		if (title != null) {
			deckRepository.updateTitle(deckId, title);
		}
		if (theme != null) {
			deckRepository.updateTheme(deckId, theme);
		}
		return newVersion;
	}

	/** 버전이 맞을 때만 지운다. 조건과 삭제가 SQL 한 문장이라 따로 버전을 올리지 않는다. */
	@Transactional
	public void delete(long deckId, long expectedVersion) {
		if (deckRepository.deleteByIdAndVersion(deckId, expectedVersion) == 0) {
			throw new ApiException(ErrorCode.VERSION_CONFLICT, "덱이 다른 곳에서 수정되었습니다. 다시 불러온 뒤 시도하세요.");
		}
	}

	/**
	 * 편집 링크 새로 만들기. 저장된 해시를 바꾸는 순간 예전 토큰은 무효다.
	 * 덱 내용이 바뀌는 것이 아니라서 버전은 올리지 않는다(열려 있는 공유 화면의 ETag나 PDF 캐시를 버릴 이유가 없다).
	 */
	@Transactional
	public String rotateEditToken(long deckId) {
		String editToken = Tokens.generate();
		deckRepository.updateEditTokenHash(deckId, Tokens.sha256Hex(editToken));
		return editToken;
	}

	/**
	 * 공유 링크를 새로 만든다. 새 토큰의 원문은 이 응답으로 한 번만 나가고, DB에는 해시만 남는다.
	 * 덱 내용이 바뀐 것이 아니라서 덱 버전은 올리지 않는다. 버전을 올리면 열려 있는 편집 화면의 다음 저장이 412가 된다.
	 * 두 기기가 동시에 부르면 나중에 커밋된 쪽의 링크만 남는다.
	 */
	@Transactional
	public String rotateShareToken(long deckId) {
		String shareToken = Tokens.generate();
		deckRepository.updateShareTokenHash(deckId, Tokens.sha256Hex(shareToken));
		return shareToken;
	}

}
