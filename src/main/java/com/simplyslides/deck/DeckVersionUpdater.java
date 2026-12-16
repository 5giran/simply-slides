package com.simplyslides.deck;

import java.time.Instant;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

/**
 * 덱 버전을 올리는 한 곳. 덱이나 슬라이드를 바꾸는 모든 요청이 트랜잭션에서 가장 먼저(다른 변경과 읽기보다 먼저) 이것을 부른다.
 *
 * 읽기보다도 먼저 불러야 하는 이유: MySQL 기본 격리 수준(REPEATABLE READ)에서 일반 SELECT는 트랜잭션의 첫 읽기 때 만든 스냅샷을 본다.
 * 잠금(increase의 UPDATE, lock의 FOR UPDATE)은 스냅샷을 만들지 않는다. 그래서 잠금 전에 어느 테이블이든 읽으면,
 * 잠금을 기다리는 동안 앞 트랜잭션이 커밋한 것을 그 뒤의 읽기가 보지 못한다.
 * 예: 슬라이드 저장이 이미지 검사(requireImagesOfDeck)를 잠금 전의 스냅샷으로 하면, 그 사이 예약 정리가 지운 이미지를
 * "있다"고 보고 저장해서 슬라이드가 없는 이미지를 가리킨다.
 *
 * 낙관적 락을 JPA @Version이 아니라 조건부 UPDATE로 구현했다.
 * - 비교할 버전이 "방금 읽은 엔티티"가 아니라 클라이언트가 If-Match로 보낸 값이다.
 * - 순서 변경은 슬라이드 여러 행만 바꾸고 덱 행은 건드리지 않는다. @Version은 덱 엔티티가 바뀔 때만 오른다.
 * - 이 UPDATE가 덱 행 잠금을 먼저 잡으므로, 같은 덱의 동시 요청은 줄을 서고 정확히 하나만 통과한다.
 * 이미지 처리처럼 버전을 올리면 안 되는 변경은 increase를 부르지 않는다. 그중 줄은 서야 하는 것(예약 정리)은 lock을 부른다.
 */
@Component
public class DeckVersionUpdater {

	private final DeckRepository deckRepository;

	DeckVersionUpdater(DeckRepository deckRepository) {
		this.deckRepository = deckRepository;
	}

	/**
	 * 버전이 expectedVersion이면 1 올리고 새 버전을 돌려준다. 아니면 412.
	 * MANDATORY: 이미 열린 트랜잭션 안에서만 부를 수 있다. 버전 올리기와 실제 변경이 함께 커밋되거나 함께 취소되어야 하기 때문이다.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public long increase(long deckId, long expectedVersion) {
		int updated = deckRepository.increaseVersion(deckId, expectedVersion, Instant.now());
		if (updated == 0) {
			throw new ApiException(ErrorCode.VERSION_CONFLICT, "덱이 다른 곳에서 수정되었습니다. 다시 불러온 뒤 시도하세요.");
		}
		return expectedVersion + 1;
	}

	/**
	 * 버전을 올리지 않고 줄만 선다. 덱이 그 사이 지워졌으면 false.
	 * 사용자가 시킨 변경이 아닌데(예약 정리) 슬라이드 저장과 겹치면 안 되는 작업이 쓴다.
	 * 버전을 올리면 편집 중인 사용자의 다음 저장이 412가 된다. 잠금만 잡으면 그 저장은 잠깐 기다렸다가 그대로 통과한다.
	 * increase와 마찬가지로 트랜잭션의 첫 읽기보다 먼저 부른다.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean lock(long deckId) {
		return deckRepository.lockById(deckId).isPresent();
	}

}
