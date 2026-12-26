package com.simplyslides;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * Issue #21: 다른 테스트는 예약을 끄고 정리를 직접 부른다. 그것만으로는 "운영에서 정말 도는가"를 알 수 없다.
 * 여기서는 예약을 켜고 간격만 짧게 줄여서, 아무도 부르지 않아도 지워지는지 본다.
 * 세 작업이다: 오래 쓰이지 않은 덱, 어느 덱도 쓰지 않는 이미지 파일, 덱이 없어진 PDF 파일.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "app.scheduling.enabled=true", "app.deck.cleanup.interval=200ms",
		"app.image.file-cleanup.interval=200ms", "app.pdf.file-cleanup.interval=200ms" })
@AutoConfigureMockMvc
class CleanupScheduleTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	S3Client s3;

	@Test
	void 예약과_정리가_켜져_있으면_정해진_간격으로_오래_쓰이지_않은_덱이_지워진다() throws Exception {
		DeckApi api = new DeckApi(mockMvc, jdbcTemplate);
		TestDeck old = api.createDeck();
		TestDeck recent = api.createDeck();
		api.lastUsedHoursAgo(old, 200 * 24);

		await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100)).until(() -> !api.deckExists(old));

		assertThat(api.deckExists(recent)).isTrue();
	}

	@Test
	void 예약과_정리가_켜져_있으면_정해진_간격으로_어느_덱도_쓰지_않는_이미지_파일이_지워진다() {
		DeckApi api = new DeckApi(mockMvc, jdbcTemplate);
		long old = api.insertImageFile(800, 600);
		long recent = api.insertImageFile(800, 600);
		jdbcTemplate.update("UPDATE image_file SET created_at = UTC_TIMESTAMP(6) - INTERVAL 25 HOUR WHERE id = ?", old);

		await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100)).until(() -> fileRows(old) == 0);

		assertThat(fileRows(recent)).isEqualTo(1);
	}

	@Test
	void 예약과_정리가_켜져_있으면_정해진_간격으로_덱이_없어진_PDF_파일이_지워진다() throws Exception {
		DeckApi api = new DeckApi(mockMvc, jdbcTemplate);
		TestDeck living = api.createDeck();
		String ownerless = "pdfs/999999991/1.pdf";
		String owned = "pdfs/" + living.id() + "/1.pdf";
		put(ownerless);
		put(owned);

		await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100)).until(() -> !stored(ownerless));

		assertThat(stored(owned)).isTrue();
	}

	private int fileRows(long fileId) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM image_file WHERE id = ?", Integer.class, fileId);
	}

	private void put(String key) {
		s3.putObject(put -> put.bucket(TestcontainersConfiguration.PRIVATE_BUCKET).key(key),
				RequestBody.fromString("%PDF-1.7 테스트"));
	}

	private boolean stored(String key) {
		try {
			s3.headObject(head -> head.bucket(TestcontainersConfiguration.PRIVATE_BUCKET).key(key));
			return true;
		}
		catch (NoSuchKeyException gone) {
			return false;
		}
	}

}
