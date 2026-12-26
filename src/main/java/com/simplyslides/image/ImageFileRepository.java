package com.simplyslides.image;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ImageFileRepository extends JpaRepository<ImageFile, Long> {

	// 유니크 인덱스(uk_image_file_content_hash)로 한 건을 찾는다.
	Optional<ImageFile> findByContentHash(String contentHash);

	/**
	 * 파일 정리가 지울 후보: 어느 덱 이미지도 가리키지 않고, 만든 지 createdBefore보다 오래된 파일을 ID 순서로 limit개.
	 * 파일 행을 ID 순서로 읽으면서 덱 이미지의 인덱스(idx_deck_image_file)에서 가리키는 행이 있는지 한 번씩 찾아본다.
	 * "아무도 쓰지 않는다"를 담은 컬럼이 없어서 인덱스 하나로 바로 고르지는 못한다. 후보가 적으면 파일 전체를 읽는다
	 * (수치: docs/performance.md "오래된 덱과 쓰이지 않는 파일의 후보 조회").
	 */
	@Query("""
			select f from ImageFile f
			where f.createdAt < :createdBefore
				and not exists (select 1 from DeckImage i where i.imageFile = f)
			order by f.id
			""")
	List<ImageFile> findUnused(Instant createdBefore, Limit limit);

	/**
	 * 지금도 어느 덱 이미지도 가리키지 않을 때만 파일 행을 지운다. 지운 행 수(1 또는 0)를 돌려준다.
	 * 후보를 읽은 뒤에 같은 사진의 업로드가 이 파일을 쓰기 시작했을 수 있다. 그래서 ID만으로 지우지 않고 조건을 DELETE 문장에 다시 담는다.
	 * 조건을 빠뜨려도 FK(fk_deck_image_file)가 가리키는 행이 있는 파일의 삭제를 거절한다. 조건은 그 경우를 오류가 아니라 0행으로 끝내려고 둔다.
	 * 부르는 쪽의 트랜잭션 안에서 돈다(ImageFileRemover). 커밋할 때까지 이 행의 잠금을 쥐고 있다.
	 */
	@Modifying
	@Query("delete from ImageFile f where f.id = :id and not exists (select 1 from DeckImage i where i.imageFile = f)")
	int deleteIfUnused(long id);

}
