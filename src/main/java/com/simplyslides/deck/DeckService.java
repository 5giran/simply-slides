package com.simplyslides.deck;

import java.time.Instant;
import java.util.List;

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

	/** 덱을 만든 직후 한 번만 내려가는 응답. 토큰 원문은 이 뒤로 서버 어디에도 없다. */
	public record CreatedDeck(String editToken, String shareToken, DeckView deck) {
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
		String editToken = Tokens.generate();
		String shareToken = Tokens.generate();
		Deck deck = deckRepository
			.save(new Deck(title, Tokens.sha256Hex(editToken), Tokens.sha256Hex(shareToken), Instant.now()));

		Slide frontCover = slideRepository.save(new Slide(deck.getId(), 0, Layout.FRONT_COVER,
				SlideContents.toJson(new SlideContent.FrontCover(coverTitle, null, null))));
		Slide backCover = slideRepository.save(new Slide(deck.getId(), 1, Layout.BACK_COVER,
				SlideContents.toJson(new SlideContent.BackCover(DEFAULT_CLOSING_MESSAGE, null, null))));

		DeckView view = new DeckView(deck.getTitle(), deck.getVersion(), deck.getCreatedAt(), deck.getUpdatedAt(),
				List.of(SlideView.of(frontCover), SlideView.of(backCover)), List.of());
		return new CreatedDeck(editToken, shareToken, view);
	}

	/** 덱 제목을 바꾸고 새 버전을 돌려준다. */
	@Transactional
	public long rename(long deckId, long expectedVersion, String title) {
		long newVersion = deckVersionUpdater.increase(deckId, expectedVersion);
		deckRepository.updateTitle(deckId, title);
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

}
