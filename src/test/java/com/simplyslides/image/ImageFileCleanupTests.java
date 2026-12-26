package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.mysql.MySQLContainer;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.deck.DeckCleanupJob;
import com.simplyslides.image.ImageFileRemover.Outcome;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.TestImages;

import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * Issue #21: 어느 덱도 쓰지 않는 이미지 파일을 지우는 예약 작업 (docs/acceptance.md 11절 "어느 덱도 쓰지 않는 이미지 파일").
 * 예약은 테스트 설정에서 꺼 두고 정리를 직접 부른다. 사진은 실제로 올리고 변환해서 MinIO에 파일이 있는 상태로 만든다.
 * 하루를 기다리지 않고 파일 행의 만든 시각을 과거로 돌린다. 정리가 저장소를 부르는 순간을 붙잡거나 실패시키려고 저장소를 감싼다(spy).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ImageFileCleanupTests {

	// 1200x900 사진은 WebP 두 크기(480, 1080)와 원본, 세 파일이 저장소에 놓인다.
	static final int FILES_PER_PHOTO = 3;

	static final ImageFileCleanupProperties DEFAULTS = new ImageFileCleanupProperties(true, Duration.ofDays(1), 100,
			Duration.ofMinutes(1));

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	S3Client s3;

	@Autowired
	MySQLContainer mysql;

	@Autowired
	ImageFileCleanupJob cleanup;

	@Autowired
	ImageFileRemover remover;

	@Autowired
	ImageFileRepository imageFiles;

	@Autowired
	DeckCleanupJob deckCleanup;

	@MockitoSpyBean
	ImageStorage storage;

	DeckApi api;

	ImageApi images;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
		// 앞 테스트가 남긴 오래된 파일 행이 지운 수를 세는 테스트에 끼지 않게, 모두 방금 만든 것으로 돌린다.
		jdbcTemplate.update(
				"UPDATE image_file SET created_at = UTC_TIMESTAMP(6) WHERE created_at < UTC_TIMESTAMP(6) - INTERVAL 12 HOUR");
	}

	@Test
	void 어느_덱_이미지도_가리키지_않고_만든_지_1일이_지난_이미지_파일은_행과_저장소의_파일이_지워진다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck deck = api.createDeck();
		ready(deck, photo);
		assertThat(storedFiles(photo)).isEqualTo(FILES_PER_PHOTO);
		// 사용자가 덱을 지웠다. 덱 이미지는 함께 지워지고 파일은 남는다.
		jdbcTemplate.update("DELETE FROM deck WHERE id = ?", deck.id());
		age(photo, 25);

		int removed = cleanup.run();

		assertThat(removed).isEqualTo(1);
		assertThat(fileRows(photo)).isZero();
		assertThat(storedFiles(photo)).isZero();
	}

	@Test
	void 다른_덱이_쓰고_있는_이미지_파일은_행도_저장소의_파일도_그대로다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck deleted = api.createDeck();
		TestDeck using = api.createDeck();
		ready(deleted, photo);
		ready(using, photo);
		jdbcTemplate.update("DELETE FROM deck WHERE id = ?", deleted.id());
		age(photo, 25);

		int removed = cleanup.run();

		assertThat(removed).isZero();
		assertThat(fileRows(photo)).isEqualTo(1);
		assertThat(storedFiles(photo)).isEqualTo(FILES_PER_PHOTO);
	}

	// 파일 행은 덱 이미지에 이어지기 직전에 만들어진다. 그 사이의 파일은 아무도 쓰지 않는 것처럼 보인다.
	@Test
	void 만든_지_1일이_안_된_이미지_파일은_아무도_쓰지_않아도_지우지_않는다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck deck = api.createDeck();
		ready(deck, photo);
		jdbcTemplate.update("DELETE FROM deck WHERE id = ?", deck.id());
		age(photo, 23);

		int removed = cleanup.run();

		assertThat(removed).isZero();
		assertThat(fileRows(photo)).isEqualTo(1);
		assertThat(storedFiles(photo)).isEqualTo(FILES_PER_PHOTO);
	}

	// 덱 정리는 DB의 행만 지운다. 저장소의 파일은 이 작업이 "주인이 없어진 것"을 찾아 지운다.
	@Test
	void 덱_정리로_지워진_덱만_쓰던_사진은_파일_정리가_지우고_다른_덱과_함께_쓰던_사진은_남는다() throws Exception {
		byte[] own = TestImages.jpeg(1200, 900);
		byte[] shared = TestImages.jpeg(1200, 900);
		TestDeck old = api.createDeck();
		TestDeck live = api.createDeck();
		ready(old, own);
		ready(old, shared);
		// 살아 있는 덱은 함께 쓰는 사진을 슬라이드에 넣었다.
		long liveImage = ready(live, shared);
		api.addSlide(live, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(liveImage));
		api.lastUsedHoursAgo(old, 200 * 24);

		deckCleanup.run();

		assertThat(api.deckExists(old)).isFalse();
		assertThat(storedFiles(own)).as("덱 정리는 저장소를 건드리지 않는다").isEqualTo(FILES_PER_PHOTO);

		age(own, 25);
		age(shared, 25);
		int removed = cleanup.run();

		assertThat(removed).isEqualTo(1);
		assertThat(fileRows(own)).isZero();
		assertThat(storedFiles(own)).isZero();
		assertThat(fileRows(shared)).isEqualTo(1);
		assertThat(storedFiles(shared)).isEqualTo(FILES_PER_PHOTO);
		// 살아 있는 덱의 공유 화면에는 그 사진이 그대로 나온다.
		mockMvc.perform(get("/api/p/" + live.shareToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.images.length()").value(1))
			.andExpect(jsonPath("$.images[0].id").value(liveImage));
	}

	// 정리는 후보를 읽은 뒤 하나씩 지운다. 그 사이에 쓰이기 시작한 파일을 지우면 그 덱의 사진이 깨진다.
	@Test
	void 후보로_읽힌_뒤_지워지기_전에_덱_이미지가_가리키기_시작한_이미지_파일은_지우지_않는다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck first = api.createDeck();
		ready(first, photo);
		jdbcTemplate.update("DELETE FROM deck_image WHERE deck_id = ?", first.id());
		age(photo, 25);

		// 정리가 하는 일을 두 단계로 나눠 부른다. 1) 후보를 읽는다.
		ImageFile candidate = imageFiles.findUnused(Instant.now().minus(Duration.ofDays(1)), Limit.of(100))
			.stream()
			.filter(file -> file.getContentHash().equals(hash(photo)))
			.findFirst()
			.orElseThrow();
		// 그 사이에 다른 덱이 같은 사진을 올렸다. 변환하지 않고 있던 파일을 쓴다.
		TestDeck second = api.createDeck();
		ready(second, photo);
		// 2) 읽어 둔 후보를 지운다. 삭제 문장이 "지금도 아무도 쓰지 않는가"를 다시 확인한다.
		Outcome outcome = remover.removeIfUnused(candidate);

		assertThat(outcome).isEqualTo(Outcome.IN_USE);
		assertThat(fileRows(photo)).isEqualTo(1);
		assertThat(storedFiles(photo)).isEqualTo(FILES_PER_PHOTO);
	}

	/**
	 * 순서가 반대인 경우: 업로드의 처리가 파일 행을 찾았는데(변환을 건너뛴다), 그 행을 정리가 먼저 지운다.
	 * 처리가 그대로 READY가 되면 저장소에 파일이 없는 이미지가 된다. 실패로 끝나도 안 된다(사용자는 사진을 올렸을 뿐이다).
	 * 정리가 "행을 지웠고 아직 커밋하지 않은" 순간을 붙잡아 두고, 그 사이에 같은 사진의 업로드를 처리시킨다.
	 */
	@Test
	void 업로드가_찾은_이미지_파일을_정리가_먼저_지우면_업로드는_실패하지_않고_다시_변환해_READY가_된다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck first = api.createDeck();
		ready(first, photo);
		long oldFileId = fileId(photo);
		jdbcTemplate.update("DELETE FROM deck_image WHERE deck_id = ?", first.id());
		age(photo, 25);
		TestDeck second = api.createDeck();
		long secondImage = images.upload(second, photo, "image/jpeg");

		// 정리는 행을 지운 뒤(커밋 전) 저장소 파일을 지운다. 저장소 삭제에 들어온 순간에 멈춰 세운다.
		CountDownLatch rowDeleted = new CountDownLatch(1);
		CountDownLatch finish = new CountDownLatch(1);
		doAnswer(call -> {
			rowDeleted.countDown();
			finish.await(20, TimeUnit.SECONDS);
			return call.callRealMethod();
		}).when(storage).deleteFile(any());

		try (ExecutorService thread = Executors.newSingleThreadExecutor()) {
			Future<Integer> cleaning = thread.submit(() -> cleanup.run());
			try {
				assertThat(rowDeleted.await(10, TimeUnit.SECONDS)).isTrue();
				// 같은 사진의 처리가 시작된다. 지운 행이 아직 커밋되지 않아서 처리에게는 그 행이 보인다.
				images.complete(second, secondImage);
				// 처리는 덱 이미지를 그 행에 이으려다(FK 검사) 정리가 쥔 행 잠금을 기다린다. 기다리는 것을 DB에서 확인한 뒤에 정리를 마저 보낸다.
				await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(50)).until(() -> lockWaits() > 0);
				assertThat(JsonPath.<String>read(images.image(second, secondImage), "$.status")).isEqualTo("PROCESSING");
			}
			finally {
				finish.countDown();
			}
			assertThat(cleaning.get(20, TimeUnit.SECONDS)).isEqualTo(1);
		}

		String done = images.awaitDone(second, secondImage);
		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("READY");
		// 정리가 지운 행이 아니라 새로 만든 행을 쓴다. 저장소에도 파일이 다시 있다.
		assertThat(fileRows(photo)).isEqualTo(1);
		assertThat(fileId(photo)).isNotEqualTo(oldFileId);
		assertThat(storedFiles(photo)).isEqualTo(FILES_PER_PHOTO);
	}

	@Test
	void 정리와_같은_사진의_업로드가_동시에_와도_READY가_된_이미지의_파일은_저장소에_있다() throws Exception {
		// 어느 쪽이 먼저인지는 타이밍에 달려 있어서 여러 번 되풀이한다. 정리의 출발을 조금씩 늦춰 겹치는 자리를 바꾼다.
		int rounds = 10;
		try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
			for (int round = 0; round < rounds; round++) {
				byte[] photo = TestImages.jpeg(1200, 900);
				TestDeck first = api.createDeck();
				ready(first, photo);
				jdbcTemplate.update("DELETE FROM deck_image WHERE deck_id = ?", first.id());
				age(photo, 25);
				TestDeck second = api.createDeck();
				long secondImage = images.upload(second, photo, "image/jpeg");
				long delayMillis = round * 4L;
				CyclicBarrier start = new CyclicBarrier(2);

				Future<Integer> cleaning = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					Thread.sleep(delayMillis);
					return cleanup.run();
				});
				Future<?> completing = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					images.complete(second, secondImage);
					return null;
				});
				cleaning.get(20, TimeUnit.SECONDS);
				completing.get(20, TimeUnit.SECONDS);
				String done = images.awaitDone(second, secondImage);

				assertThat(JsonPath.<String>read(done, "$.status")).as("%d번째 시도", round + 1).isEqualTo("READY");
				assertThat(fileRows(photo)).as("%d번째 시도: 파일 행", round + 1).isEqualTo(1);
				assertThat(storedFiles(photo)).as("%d번째 시도: 저장소의 파일", round + 1).isEqualTo(FILES_PER_PHOTO);
			}
		}
	}

	@Test
	void 저장소_삭제가_실패하면_그_이미지_파일의_행은_지워진_채로_실행을_멈추고_나머지_후보는_그대로_남는다() throws Exception {
		long firstFile = api.insertImageFile(800, 600);
		long secondFile = api.insertImageFile(800, 600);
		jdbcTemplate.update("UPDATE image_file SET created_at = UTC_TIMESTAMP(6) - INTERVAL 25 HOUR WHERE id IN (?, ?)",
				firstFile, secondFile);
		doThrow(SdkClientException.create("저장소에 닿지 못했다")).doCallRealMethod().when(storage).deleteFile(any());

		int removed = cleanup.run();

		// 첫 파일: 행은 지웠다(되돌리면 일부 파일만 지워진 채로 행이 남는다). 지운 것으로 세지는 않는다.
		assertThat(removed).isZero();
		assertThat(fileRowsById(firstFile)).isZero();
		// 둘째 파일: 저장소가 안 되는 동안 계속하지 않는다.
		assertThat(fileRowsById(secondFile)).isEqualTo(1);

		// 저장소가 돌아온 다음 실행.
		assertThat(cleanup.run()).isEqualTo(1);
		assertThat(fileRowsById(secondFile)).isZero();
	}

	@Test
	void 한_번_실행은_상한까지만_지우고_남은_것은_다음_실행이_지운다() {
		for (int i = 0; i < 3; i++) {
			long file = api.insertImageFile(800, 600);
			jdbcTemplate.update("UPDATE image_file SET created_at = UTC_TIMESTAMP(6) - INTERVAL 25 HOUR WHERE id = ?",
					file);
		}
		ImageFileCleanupJob two = jobWith(new ImageFileCleanupProperties(true, Duration.ofDays(1), 2,
				Duration.ofMinutes(1)));
		// 시간 상한이 0이면 첫 파일을 지우기 전에 이미 넘었다.
		ImageFileCleanupJob noTime = jobWith(new ImageFileCleanupProperties(true, Duration.ofDays(1), 100,
				Duration.ZERO));

		assertThat(noTime.run()).isZero();
		assertThat(two.run()).isEqualTo(2);
		assertThat(two.run()).isEqualTo(1);
		assertThat(two.run()).isZero();
	}

	@Test
	void 설정이_꺼져_있으면_쓰이지_않는_파일도_지우지_않는다() {
		long file = api.insertImageFile(800, 600);
		jdbcTemplate.update("UPDATE image_file SET created_at = UTC_TIMESTAMP(6) - INTERVAL 25 HOUR WHERE id = ?", file);
		ImageFileCleanupJob disabled = jobWith(new ImageFileCleanupProperties(false, Duration.ofDays(1), 100,
				Duration.ofMinutes(1)));

		assertThat(disabled.run()).isZero();
		assertThat(fileRowsById(file)).isEqualTo(1);
	}

	// Spring을 띄우지 않고 확인한다. 테스트 설정이 덮어쓰기 전의, 운영에 나가는 파일을 읽는다.
	@Test
	void 배포되는_기본값은_파일_정리_꺼짐이고_만든_뒤_1일_주기_1시간_한_번에_100개_1분이다() throws Exception {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources()
			.addLast(new ResourcePropertySource(new ClassPathResource("application.properties")));
		Binder binder = Binder.get(environment);

		ImageFileCleanupProperties properties = binder
			.bind("app.image.file-cleanup", ImageFileCleanupProperties.class)
			.get();

		// 켜는 환경 변수가 이 테스트를 돌리는 환경에 없어야 기본값을 본다.
		assertThat(System.getenv("FILE_CLEANUP_ENABLED")).isNull();
		assertThat(properties.enabled()).isFalse();
		assertThat(properties.minAge()).isEqualTo(DEFAULTS.minAge());
		assertThat(properties.batchSize()).isEqualTo(DEFAULTS.batchSize());
		assertThat(properties.maxRunTime()).isEqualTo(DEFAULTS.maxRunTime());
		assertThat(binder.bind("app.image.file-cleanup.interval", Duration.class).get())
			.isEqualTo(Duration.ofHours(1));
	}

	private ImageFileCleanupJob jobWith(ImageFileCleanupProperties properties) {
		return new ImageFileCleanupJob(imageFiles, remover, properties);
	}

	/** 사진을 올리고 처리가 끝나(READY) 저장소에 파일이 놓일 때까지 기다린다. 덱 이미지 ID를 돌려준다. */
	private long ready(TestDeck deck, byte[] photo) throws Exception {
		String done = images.process(deck, photo, "image/jpeg");
		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("READY");
		return ((Number) JsonPath.read(done, "$.id")).longValue();
	}

	private static String hash(byte[] photo) {
		return ImageProcessor.sha256Hex(photo);
	}

	/** 이 사진의 파일 행을 만든 지 hours시간이 지난 것으로 돌린다. */
	private void age(byte[] photo, int hours) {
		jdbcTemplate.update(
				"UPDATE image_file SET created_at = UTC_TIMESTAMP(6) - INTERVAL ? HOUR WHERE content_hash = ?", hours,
				hash(photo));
	}

	private int fileRows(byte[] photo) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM image_file WHERE content_hash = ?", Integer.class,
				hash(photo));
	}

	private int fileRowsById(long fileId) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM image_file WHERE id = ?", Integer.class, fileId);
	}

	private long fileId(byte[] photo) {
		return jdbcTemplate.queryForObject("SELECT id FROM image_file WHERE content_hash = ?", Long.class,
				hash(photo));
	}

	/** 1200x900 사진의 파일 가운데 저장소에 있는 수: WebP 두 크기(공개 버킷)와 원본(비공개 버킷). */
	private int storedFiles(byte[] photo) {
		String hash = hash(photo);
		int stored = 0;
		for (int width : new int[] { 480, 1080 }) {
			stored += exists(TestcontainersConfiguration.PUBLIC_BUCKET, hash + "/" + width + ".webp") ? 1 : 0;
		}
		stored += exists(TestcontainersConfiguration.PRIVATE_BUCKET, "originals/" + hash) ? 1 : 0;
		return stored;
	}

	private boolean exists(String bucket, String key) {
		try {
			s3.headObject(head -> head.bucket(bucket).key(key));
			return true;
		}
		catch (NoSuchKeyException gone) {
			return false;
		}
	}

	/** 지금 행 잠금을 기다리는 문장의 수. 테스트 계정은 이 표를 볼 권한이 없어서 root로 본다. */
	private int lockWaits() throws Exception {
		try (Connection root = DriverManager.getConnection(mysql.getJdbcUrl(), "root", mysql.getPassword());
				Statement statement = root.createStatement();
				ResultSet row = statement.executeQuery("SELECT COUNT(*) FROM performance_schema.data_lock_waits")) {
			row.next();
			return row.getInt(1);
		}
	}

}
