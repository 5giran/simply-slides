package com.simplyslides;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * docs/erd.md의 테이블과 핵심 제약이 마이그레이션에 그대로 들어갔는지 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class SchemaTests {

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void erd의_테이블_다섯_개가_있다() {
		List<String> tables = jdbcTemplate.queryForList("""
				SELECT table_name FROM information_schema.tables
				WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history'
				""", String.class);

		assertThat(tables).containsExactlyInAnyOrder("deck", "slide", "image_file", "deck_image", "pdf_export");
	}

	@Test
	void 유니크_키는_erd에_적힌_것만_있다() {
		List<String> uniqueKeys = jdbcTemplate.queryForList("""
				SELECT CONCAT(table_name, '(', GROUP_CONCAT(column_name ORDER BY seq_in_index), ')')
				FROM information_schema.statistics
				WHERE table_schema = DATABASE() AND non_unique = 0 AND index_name <> 'PRIMARY'
				  AND table_name <> 'flyway_schema_history'
				GROUP BY table_name, index_name
				""", String.class);

		assertThat(uniqueKeys).containsExactlyInAnyOrder("deck(edit_token_hash)", "deck(share_token_hash)",
				"image_file(content_hash)", "deck_image(deck_id,image_file_id)", "pdf_export(deck_id,deck_version)");
	}

	// 예약 정리가 "오래된 FAILED / UPLOADING"만 읽는 길이다(V3). 칸의 순서가 바뀌면 시각 범위로 읽지 못한다.
	@Test
	void 덱_이미지에_상태와_상태_변경_시각_순서의_인덱스가_있다() {
		String columns = jdbcTemplate.queryForObject("""
				SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics
				WHERE table_schema = DATABASE() AND table_name = 'deck_image'
				  AND index_name = 'idx_deck_image_status_changed'
				""", String.class);

		assertThat(columns).isEqualTo("status,status_changed_at");
	}

	// 유니크로 두면 순서를 한 칸씩 미는 도중에 같은 순서가 잠깐 겹쳐 실패한다.
	@Test
	void 슬라이드_순서_인덱스는_유니크가_아니다() {
		Integer nonUnique = jdbcTemplate.queryForObject("""
				SELECT DISTINCT non_unique FROM information_schema.statistics
				WHERE table_schema = DATABASE() AND table_name = 'slide' AND index_name = 'idx_slide_deck_position'
				""", Integer.class);

		assertThat(nonUnique).isEqualTo(1);
	}

}
