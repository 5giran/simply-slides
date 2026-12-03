package com.simplyslides.deck;

import java.time.Instant;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

/**
 * 덱 버전을 올리는 한 곳. 덱이나 슬라이드를 바꾸는 모든 요청이 다른 변경보다 먼저 이것을 부른다.
 *
 * 낙관적 락을 JPA @Version이 아니라 조건부 UPDATE로 구현했다.
 * - 비교할 버전이 "방금 읽은 엔티티"가 아니라 클라이언트가 If-Match로 보낸 값이다.
 * - 순서 변경은 슬라이드 여러 행만 바꾸고 덱 행은 건드리지 않는다. @Version은 덱 엔티티가 바뀔 때만 오른다.
 * - 이 UPDATE가 덱 행 잠금을 먼저 잡으므로, 같은 덱의 동시 요청은 줄을 서고 정확히 하나만 통과한다.
 * 이미지 처리처럼 버전을 올리면 안 되는 변경은 이것을 부르지 않으면 된다.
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

}
