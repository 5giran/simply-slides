package com.simplyslides.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.deck.DeckCleanupJob;
import com.simplyslides.deck.DeckRepository;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * Issue #21: 덱이 없어진 PDF 파일을 저장소에서 지우는 예약 작업 (docs/acceptance.md 11절 "덱이 없어진 PDF 파일").
 * 예약은 테스트 설정에서 꺼 두고 정리를 직접 부른다. PDF 파일은 렌더링하지 않고 저장소(MinIO)에 직접 올려 둔다.
 * 정리는 파일의 내용을 보지 않고 이름(pdfs/{덱 ID}/{덱 버전}.pdf)만 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class PdfFileCleanupTests {

	static final String BUCKET = TestcontainersConfiguration.PRIVATE_BUCKET;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	S3Client s3;

	@Autowired
	PdfStorage storage;

	@Autowired
	DeckRepository decks;

	@Autowired
	DeckCleanupJob deckCleanup;

	DeckApi api;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		// 읽는 순서를 세는 테스트가 있어서, 앞 테스트가 저장소에 남긴 PDF 파일을 모두 치우고 시작한다.
		for (S3Object left : s3.listObjectsV2(list -> list.bucket(BUCKET).prefix("pdfs/")).contents()) {
			s3.deleteObject(delete -> delete.bucket(BUCKET).key(left.key()));
		}
	}

	@Test
	void 덱이_없는_PDF_파일은_저장소에서_지워지고_살아_있는_덱의_PDF_파일은_남는다() throws Exception {
		TestDeck living = api.createDeck();
		TestDeck deleted = api.createDeck();
		put(PdfStorage.key(living.id(), 1));
		put(PdfStorage.key(living.id(), 2));
		put(PdfStorage.key(deleted.id(), 1));
		put(PdfStorage.key(deleted.id(), 4));
		// 사용자가 덱을 지웠다. PDF 작업 행은 함께 지워지고 파일은 남는다.
		jdbcTemplate.update("DELETE FROM deck WHERE id = ?", deleted.id());

		int removed = job(500).run();

		assertThat(removed).isEqualTo(2);
		assertThat(exists(PdfStorage.key(deleted.id(), 1))).isFalse();
		assertThat(exists(PdfStorage.key(deleted.id(), 4))).isFalse();
		// 살아 있는 덱은 예전 버전의 파일도 그대로다.
		assertThat(exists(PdfStorage.key(living.id(), 1))).isTrue();
		assertThat(exists(PdfStorage.key(living.id(), 2))).isTrue();
	}

	// 덱 정리는 DB의 행만 지운다. 저장소의 파일은 이 작업이 "덱이 없어진 것"을 찾아 지운다.
	@Test
	void 덱_정리로_지워진_덱의_PDF_파일은_파일_정리가_지운다() throws Exception {
		TestDeck old = api.createDeck();
		api.insertPdfExport(old.id(), api.version(old), "READY");
		String key = PdfStorage.key(old.id(), api.version(old));
		put(key);
		api.lastUsedHoursAgo(old, 200 * 24);

		deckCleanup.run();

		assertThat(api.deckExists(old)).isFalse();
		assertThat(api.count("pdf_export", old.id())).isZero();
		assertThat(exists(key)).as("덱 정리는 저장소를 건드리지 않는다").isTrue();

		assertThat(job(500).run()).isEqualTo(1);
		assertThat(exists(key)).isFalse();
	}

	@Test
	void 한_번_실행은_정해진_수만큼만_읽고_다음_실행은_그다음부터_읽으며_끝까지_읽으면_처음으로_돌아간다() {
		// 없는 덱의 파일 다섯 개. 이름 순서는 버전 순서와 같다(1.pdf ~ 5.pdf).
		long gone = 999_999_991L;
		for (int version = 1; version <= 5; version++) {
			put(PdfStorage.key(gone, version));
		}
		PdfFileCleanupJob two = job(2);

		// 1번째, 2번째 실행: 두 개씩만 읽고 지운다.
		assertThat(two.run()).isEqualTo(2);
		assertThat(keys()).containsExactly(PdfStorage.key(gone, 3), PdfStorage.key(gone, 4), PdfStorage.key(gone, 5));
		assertThat(two.run()).isEqualTo(2);
		assertThat(keys()).containsExactly(PdfStorage.key(gone, 5));

		// 읽던 곳(4.pdf)보다 앞에 파일이 다시 생겼다.
		put(PdfStorage.key(gone, 1));

		// 3번째 실행: 읽던 곳 다음(5.pdf)만 읽는다. 처음부터 읽었다면 1.pdf도 지웠을 것이다.
		assertThat(two.run()).isEqualTo(1);
		assertThat(keys()).containsExactly(PdfStorage.key(gone, 1));

		// 4번째 실행: 앞 실행이 끝까지 읽었으므로 처음으로 돌아가 1.pdf를 지운다.
		assertThat(two.run()).isEqualTo(1);
		assertThat(keys()).isEmpty();
	}

	@Test
	void 이름이_PDF_파일의_모양이_아닌_키는_주인을_알_수_없는_것으로_보고_지우지_않는다() {
		put("pdfs/readme.txt");
		put("pdfs/abc/1.pdf");
		put("pdfs/999999999/latest.pdf");

		assertThat(job(500).run()).isZero();
		assertThat(keys()).containsExactlyInAnyOrder("pdfs/readme.txt", "pdfs/abc/1.pdf", "pdfs/999999999/latest.pdf");

		assertThat(PdfStorage.deckIdOf("pdfs/12/3.pdf")).hasValue(12);
		assertThat(PdfStorage.deckIdOf(PdfStorage.key(9_000_000_000L, 77))).hasValue(9_000_000_000L);
		for (String other : List.of("pdfs/readme.txt", "pdfs/abc/1.pdf", "pdfs/12/latest.pdf", "pdfs/12/3.pdf.bak",
				"pdfs//3.pdf", "pdfs/012/3.pdf", "pdfs/12/3/4.pdf", "uploads/12", "originals/12/3.pdf")) {
			assertThat(PdfStorage.deckIdOf(other)).as(other).isEmpty();
		}
	}

	@Test
	void 실행_시간_상한을_넘으면_멈추고_남은_것은_다음_실행이_지운다() {
		put("pdfs/999999991/1.pdf");
		put("pdfs/999999992/1.pdf");
		// 시간 상한이 0이면 첫 파일을 지우기 전에 이미 넘었다.
		PdfFileCleanupJob noTime = new PdfFileCleanupJob(storage, decks,
				new PdfFileCleanupProperties(true, 500, Duration.ZERO));

		assertThat(noTime.run()).isZero();
		assertThat(keys()).hasSize(2);

		assertThat(job(500).run()).isEqualTo(2);
		assertThat(keys()).isEmpty();
	}

	@Test
	void 설정이_꺼져_있으면_덱이_없는_PDF_파일도_지우지_않는다() {
		put("pdfs/999999991/1.pdf");
		PdfFileCleanupJob disabled = new PdfFileCleanupJob(storage, decks,
				new PdfFileCleanupProperties(false, 500, Duration.ofMinutes(1)));

		assertThat(disabled.run()).isZero();
		assertThat(exists("pdfs/999999991/1.pdf")).isTrue();
	}

	// Spring을 띄우지 않고 확인한다. 테스트 설정이 덮어쓰기 전의, 운영에 나가는 파일을 읽는다.
	@Test
	void 배포되는_기본값은_PDF_파일_정리_꺼짐이고_주기_1시간_한_번에_500개_1분이다() throws Exception {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources()
			.addLast(new ResourcePropertySource(new ClassPathResource("application.properties")));
		Binder binder = Binder.get(environment);

		PdfFileCleanupProperties properties = binder.bind("app.pdf.file-cleanup", PdfFileCleanupProperties.class)
			.get();

		// 켜는 환경 변수가 이 테스트를 돌리는 환경에 없어야 기본값을 본다.
		assertThat(System.getenv("FILE_CLEANUP_ENABLED")).isNull();
		assertThat(properties.enabled()).isFalse();
		assertThat(properties.batchSize()).isEqualTo(500);
		assertThat(properties.maxRunTime()).isEqualTo(Duration.ofMinutes(1));
		assertThat(binder.bind("app.pdf.file-cleanup.interval", Duration.class).get()).isEqualTo(Duration.ofHours(1));
	}

	// 테스트마다 새로 만든다. 읽던 곳을 기억하는 작업이라, 앞 테스트가 읽던 곳에서 이어 읽지 않게 한다.
	private PdfFileCleanupJob job(int batchSize) {
		return new PdfFileCleanupJob(storage, decks,
				new PdfFileCleanupProperties(true, batchSize, Duration.ofMinutes(1)));
	}

	private void put(String key) {
		s3.putObject(put -> put.bucket(BUCKET).key(key), RequestBody.fromString("%PDF-1.7 테스트"));
	}

	private boolean exists(String key) {
		try {
			s3.headObject(head -> head.bucket(BUCKET).key(key));
			return true;
		}
		catch (NoSuchKeyException gone) {
			return false;
		}
	}

	private List<String> keys() {
		return s3.listObjectsV2(list -> list.bucket(BUCKET).prefix("pdfs/")).contents().stream().map(S3Object::key).toList();
	}

}
