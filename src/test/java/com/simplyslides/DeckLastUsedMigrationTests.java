package com.simplyslides;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.mysql.MySQLContainer;

/**
 * Issue #21: 마지막 사용 시각(deck.last_used_at)을 더하는 마이그레이션.
 * 이 기능에서 가장 위험한 순간은 배포다. 이미 있는 덱에 채우는 값이 틀리면 정리를 켜자마자 덱이 지워진다.
 * 운영과 같은 순서를 빈 데이터베이스에서 다시 밟는다: 이 마이그레이션 직전까지 올림 → 덱을 넣음 → 끝까지 올림.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DeckLastUsedMigrationTests {

	static final String SCHEMA = "migration_last_used";

	@Autowired
	MySQLContainer mysql;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void 이_기능_전에_만든_덱의_마지막_사용_시각은_마이그레이션을_실행한_시각이다() throws Exception {
		// 데이터베이스를 새로 만들 권한은 root에게만 있다(Testcontainers는 root 비밀번호를 테스트 계정과 같게 둔다).
		FluentConfiguration flyway = Flyway.configure()
			.dataSource(mysql.getJdbcUrl(), "root", mysql.getPassword())
			.schemas(SCHEMA)
			.locations("classpath:db/migration");
		flyway.target(versionBefore(flyway, "deck last used")).load().migrate();

		try (Connection connection = DriverManager.getConnection(mysql.getJdbcUrl(), "root", mysql.getPassword());
				Statement statement = connection.createStatement()) {
			// 400일 전에 만들고 고친 뒤로는 보기만 한 덱. 조회는 이 컬럼이 생기기 전이라 기록이 없다.
			statement.executeUpdate("""
					INSERT INTO %s.deck (title, edit_token_hash, share_token_hash, version, created_at, updated_at)
					VALUES ('예전 덱', REPEAT('a', 64), REPEAT('b', 64), 3,
						UTC_TIMESTAMP(6) - INTERVAL 400 DAY, UTC_TIMESTAMP(6) - INTERVAL 400 DAY)
					""".formatted(SCHEMA));

			flyway.target(MigrationVersion.LATEST).load().migrate();

			try (ResultSet row = statement.executeQuery("""
					SELECT TIMESTAMPDIFF(SECOND, last_used_at, UTC_TIMESTAMP(6)),
						TIMESTAMPDIFF(DAY, updated_at, UTC_TIMESTAMP(6))
					FROM %s.deck
					""".formatted(SCHEMA))) {
				assertThat(row.next()).isTrue();
				assertThat(row.getLong(1)).as("마지막 사용: 방금").isBetween(0L, 60L);
				assertThat(row.getLong(2)).as("수정 시각은 그대로 400일 전").isEqualTo(400);
			}
			statement.executeUpdate("DROP DATABASE " + SCHEMA);
		}
	}

	// 정리가 가장 오래 쓰이지 않은 덱부터 상한만큼만 읽는 길이다. 없으면 실행할 때마다 덱 전체를 읽고 정렬한다.
	@Test
	void 덱에_마지막_사용_시각의_인덱스가_있고_빈_값을_받지_않는다() {
		String columns = jdbcTemplate.queryForObject("""
				SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics
				WHERE table_schema = DATABASE() AND table_name = 'deck' AND index_name = 'idx_deck_last_used'
				""", String.class);
		String nullable = jdbcTemplate.queryForObject("""
				SELECT is_nullable FROM information_schema.columns
				WHERE table_schema = DATABASE() AND table_name = 'deck' AND column_name = 'last_used_at'
				""", String.class);

		assertThat(columns).isEqualTo("last_used_at");
		assertThat(nullable).isEqualTo("NO");
	}

	/** 설명이 description인 마이그레이션의 바로 앞 버전. 마이그레이션 번호가 바뀌어도 이 테스트는 그대로다. */
	private static MigrationVersion versionBefore(FluentConfiguration flyway, String description) {
		List<MigrationInfo> all = List.of(flyway.load().info().all());
		for (int i = 1; i < all.size(); i++) {
			if (all.get(i).getDescription().equals(description)) {
				return all.get(i - 1).getVersion();
			}
		}
		throw new IllegalStateException("마이그레이션을 찾지 못함: " + description);
	}

}
