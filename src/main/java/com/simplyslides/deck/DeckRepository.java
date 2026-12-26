package com.simplyslides.deck;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface DeckRepository extends JpaRepository<Deck, Long> {

	// 편집 요청의 시작. uk_deck_edit_token_hash 인덱스로 한 건을 찾는다.
	Optional<Deck> findByEditTokenHash(String editTokenHash);

	/**
	 * 공유 조회의 시작. 덱 한 건과 덱 이미지의 마지막 상태 변경 시각(가벼운 집계)을 쿼리 한 번으로 읽는다.
	 * uk_deck_share_token_hash로 덱을 찾고, 집계는 idx_deck_image_deck_status로 이 덱의 이미지 행만 본다.
	 */
	@Query("""
			select new com.simplyslides.deck.SharedDeckHead(d.id, d.title, d.theme, d.version, d.lastUsedAt,
				(select max(i.statusChangedAt) from DeckImage i where i.deckId = d.id))
			from Deck d where d.shareTokenHash = :shareTokenHash
			""")
	Optional<SharedDeckHead> findSharedHead(String shareTokenHash);

	/**
	 * 버전이 기대한 값일 때만 1 올린다. 바뀐 행 수(1 또는 0)를 돌려준다.
	 * 이 UPDATE는 덱 행에 잠금을 걸고 트랜잭션이 끝날 때까지 쥔다. 같은 덱을 바꾸려는 다른 요청은 여기서 기다렸다가,
	 * 앞 요청이 커밋되면 버전이 이미 달라져 0을 받는다.
	 */
	@Modifying
	@Query("update Deck d set d.version = d.version + 1, d.updatedAt = :now where d.id = :id and d.version = :expectedVersion")
	int increaseVersion(long id, long expectedVersion, Instant now);

	/**
	 * 버전은 그대로 두고 덱 행 잠금만 잡는다. 트랜잭션이 끝날 때 풀린다. 덱이 없으면 비어 있다.
	 * increaseVersion의 UPDATE와 같은 행을 잠그므로, 덱을 바꾸는 요청과 여기서 줄을 선다.
	 */
	@Query(value = "SELECT id FROM deck WHERE id = :id FOR UPDATE", nativeQuery = true)
	Optional<Long> lockById(long id);

	@Modifying
	@Query("update Deck d set d.title = :title where d.id = :id")
	int updateTitle(long id, String title);

	@Modifying
	@Query("update Deck d set d.theme = :theme where d.id = :id")
	int updateTheme(long id, Theme theme);

	// 저장된 해시를 바꾸면 예전 편집 토큰은 더 이상 어떤 덱도 찾지 못한다.
	@Modifying
	@Query("update Deck d set d.editTokenHash = :editTokenHash where d.id = :id")
	int updateEditTokenHash(long id, String editTokenHash);

	// 공유 토큰도 같다. 예전 공유 링크는 이 UPDATE가 커밋된 뒤의 조회부터 404다(예전 해시는 어디에도 남기지 않는다).
	@Modifying
	@Query("update Deck d set d.shareTokenHash = :shareTokenHash where d.id = :id")
	int updateShareTokenHash(long id, String shareTokenHash);

	// 슬라이드, 덱 이미지, PDF 작업은 FK의 ON DELETE CASCADE로 DB가 함께 지운다.
	@Modifying
	@Query("delete from Deck d where d.id = :id and d.version = :expectedVersion")
	int deleteByIdAndVersion(long id, long expectedVersion);

	/**
	 * 마지막 사용 시각을 now로 고친다. 기록된 시각이 staleBefore보다 앞설 때만 고친다. 바뀐 행 수(1 또는 0)를 돌려준다.
	 * 같은 덱의 요청이 동시에 여럿 와도 고치는 것은 하나다. 버전과 수정 시각은 건드리지 않는다(덱 내용이 바뀐 것이 아니다).
	 */
	@Transactional
	@Modifying
	@Query("update Deck d set d.lastUsedAt = :now where d.id = :id and d.lastUsedAt < :staleBefore")
	int recordUse(long id, Instant now, Instant staleBefore);

	/**
	 * 예약 정리가 지울 후보: 마지막으로 쓰인 시각이 before보다 앞선 덱을 가장 오래 쓰이지 않은 것부터 limit개.
	 * idx_deck_last_used(last_used_at)의 순서 그대로 읽는다. 대상이 아닌 덱(대부분)은 읽지 않는다.
	 */
	@Query("select d from Deck d where d.lastUsedAt < :before order by d.lastUsedAt, d.id")
	List<Deck> findUnusedSince(Instant before, Limit limit);

	/**
	 * 후보 중 지금도 오래 쓰이지 않은 덱만 지운다. 지운 행 수(1 또는 0)를 돌려준다.
	 * 후보를 읽은 뒤에 덱이 다시 쓰였을 수 있다(누가 공유 링크를 열어 시각이 새로 찍혔다). 그래서 ID만으로 지우지 않고 조건을 DELETE 문장에 다시 담는다.
	 * 기록하는 UPDATE(recordUse)와 이 DELETE는 같은 덱 행의 잠금에서 줄을 선다. 기록이 먼저 커밋되면 이 문장은 새 시각을 보고 0행으로 끝난다.
	 * 슬라이드, 덱 이미지, PDF 작업은 FK의 ON DELETE CASCADE로 DB가 함께 지운다. 문장 하나가 곧 트랜잭션 하나다.
	 */
	@Transactional
	@Modifying
	@Query("delete from Deck d where d.id = :id and d.lastUsedAt < :before")
	int deleteIfUnusedSince(long id, Instant before);

	/** ids 가운데 지금 있는 덱의 ID. PDF 파일 정리가 "덱이 없어진 파일"을 가릴 때 쓴다. 기본 키로 찾는다. */
	@Query("select d.id from Deck d where d.id in :ids")
	List<Long> findExistingIds(Collection<Long> ids);

}
