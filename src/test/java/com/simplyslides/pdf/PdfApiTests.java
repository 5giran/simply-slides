package com.simplyslides.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.pdf.RenderTokens.Grant;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.PdfApi;
import com.simplyslides.support.QueryCounter;
import com.sun.net.httpserver.HttpServer;

import jakarta.persistence.EntityManagerFactory;

/**
 * Issue #14 완료 조건: PDF 요청·조회 API, 대기열, 렌더링 토큰, 인쇄용 조회 (docs/acceptance.md 7절).
 * 동시 렌더링 1, 대기열 5, 토큰 2분은 운영 값 그대로다.
 *
 * Gotenberg 호출 한 곳만 "가짜 크롬"으로 바꾼다. 가짜 크롬은 진짜 인쇄 화면이 하는 일을 그대로 한다:
 * 주소의 # 뒤에서 렌더링 토큰을 읽어 인쇄용 조회(GET /api/print)를 부르고, 받으면 PDF를, 못 받으면 Gotenberg처럼 409를 돌려준다.
 * 그래서 작업 행, 대기열, 토큰, 버전 확인, 파일 저장은 모두 실제 코드와 실제 MySQL·Redis·MinIO를 거친다.
 * 진짜 크롬으로 그린 PDF의 내용(쪽 수, 글자, 16:9)은 PdfRenderTests가 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class PdfApiTests {

	static final int QUEUE_CAPACITY = 5;

	static final byte[] FAKE_PDF = "%PDF-1.4 fake".getBytes(StandardCharsets.US_ASCII);

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	StringRedisTemplate redis;

	// 실제 객체다. 토큰을 만들지 못하는 경우(Redis 장애)를 만들 때만 가로챈다.
	@MockitoSpyBean
	RenderTokens renderTokens;

	@Autowired
	PdfQueue pdfQueue;

	@Autowired
	EntityManagerFactory entityManagerFactory;

	// 실제 객체를 그대로 쓰되, Gotenberg를 부르는 메서드만 앞에서 가로챈다.
	@MockitoSpyBean
	GotenbergClient gotenberg;

	DeckApi api;

	PdfApi pdf;

	// 가짜 크롬이 받은 렌더링 토큰(주소의 # 뒤).
	final List<String> tokens = new CopyOnWriteArrayList<>();

	// 가짜 크롬이 인쇄용 조회를 부르기 직전에 할 일("그 사이에 덱이 바뀌는" 경우를 만든다).
	volatile Runnable beforePrint = () -> {
	};

	// 닫혀 있으면 가짜 크롬이 문 앞에서 기다린다. 렌더링 스레드를 붙잡아 대기열을 채울 때 쓴다.
	volatile CountDownLatch gate = new CountDownLatch(0);

	@BeforeEach
	void setUp() throws Exception {
		api = new DeckApi(mockMvc, jdbcTemplate);
		pdf = new PdfApi(mockMvc);
		doAnswer(call -> {
			gate.await();
			return fakeChrome(call.getArgument(0));
		}).when(gotenberg).render(anyString());
	}

	@AfterEach
	void openGate() {
		gate.countDown();
	}

	@Test
	void PDF를_요청하면_202와_작업_ID가_오고_작업은_QUEUED_RENDERING_READY로_진행된다() throws Exception {
		TestDeck deck = api.createDeck();
		gate = new CountDownLatch(1);

		String accepted = pdf.request(deck).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
		long jobId = ((Number) JsonPath.read(accepted, "$.id")).longValue();

		assertThat(JsonPath.<String>read(accepted, "$.status")).isEqualTo("QUEUED");
		// 렌더링 스레드가 작업을 집었다(가짜 크롬은 아직 문 앞에 있다).
		pdf.awaitStatus(deck, jobId, "RENDERING");
		gate.countDown();
		String done = pdf.awaitDone(deck, jobId);
		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<String>read(done, "$.downloadUrl")).isNotBlank();
	}

	@Test
	void 같은_덱_버전으로_다시_요청하면_렌더링_없이_200과_다운로드_주소가_바로_온다() throws Exception {
		TestDeck deck = api.createDeck();
		long jobId = pdf.requestJob(deck);
		pdf.awaitStatus(deck, jobId, "READY");

		pdf.request(deck)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(jobId))
			.andExpect(jsonPath("$.status").value("READY"))
			.andExpect(jsonPath("$.downloadUrl").isNotEmpty())
			.andExpect(jsonPath("$.downloadUrlExpiresAt").isNotEmpty());

		// Gotenberg 호출은 첫 요청의 한 번뿐이다(두 번째 요청은 0번).
		verify(gotenberg, times(1)).render(anyString());
		assertThat(api.count("pdf_export", deck.id())).isEqualTo(1);
	}

	@Test
	void 같은_덱_버전으로_요청_두_개가_동시에_오면_작업_행은_1개이고_두_요청_모두_같은_작업_ID를_받는다() throws Exception {
		TestDeck deck = api.createDeck();
		gate = new CountDownLatch(1);
		CyclicBarrier together = new CyclicBarrier(2);
		List<Future<MockHttpServletResponse>> responses = new ArrayList<>();
		try (ExecutorService clients = Executors.newFixedThreadPool(2)) {
			for (int i = 0; i < 2; i++) {
				responses.add(clients.submit(() -> {
					together.await();
					return pdf.request(deck).andReturn().getResponse();
				}));
			}
			List<Long> jobIds = new ArrayList<>();
			for (Future<MockHttpServletResponse> response : responses) {
				assertThat(response.get().getStatus()).isEqualTo(202);
				jobIds.add(((Number) JsonPath.read(response.get().getContentAsString(), "$.id")).longValue());
			}

			assertThat(jobIds.get(0)).isEqualTo(jobIds.get(1));
			assertThat(api.count("pdf_export", deck.id())).isEqualTo(1);
			gate.countDown();
			pdf.awaitStatus(deck, jobIds.get(0), "READY");
		}
		// 작업도 한 번만 대기열에 들어갔다.
		verify(gotenberg, times(1)).render(anyString());
	}

	@Test
	void 슬라이드를_수정한_뒤_요청하면_새_작업이_생긴다() throws Exception {
		TestDeck deck = api.createDeck();
		long first = pdf.requestJob(deck);
		pdf.awaitStatus(deck, first, "READY");

		api.addStatement(deck, "새 문장");
		long second = pdf.requestJob(deck);

		assertThat(second).isNotEqualTo(first);
		pdf.awaitStatus(deck, second, "READY");
		assertThat(api.count("pdf_export", deck.id())).isEqualTo(2);
		verify(gotenberg, times(2)).render(anyString());
	}

	@Test
	void 덱에_PROCESSING_상태_이미지가_있으면_409_IMAGES_PROCESSING이다() throws Exception {
		TestDeck deck = api.createDeck();
		api.insertDeckImage(deck.id(), null, "PROCESSING");

		pdf.request(deck).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IMAGES_PROCESSING"));

		assertThat(api.count("pdf_export", deck.id())).isZero();
	}

	@Test
	void 동시_렌더링_1과_대기열_5가_모두_찼을_때_요청하면_503_QUEUE_FULL이고_자리가_나면_같은_작업이_다시_만들어진다() throws Exception {
		gate = new CountDownLatch(1);
		Map<TestDeck, Long> accepted = new LinkedHashMap<>();
		TestDeck rendering = api.createDeck();
		accepted.put(rendering, pdf.requestJob(rendering));
		// 렌더링 스레드가 첫 작업을 집은 뒤에 다음 5개를 보낸다. 그래야 5개가 모두 대기열에 선다.
		pdf.awaitStatus(rendering, accepted.get(rendering), "RENDERING");
		for (int i = 0; i < QUEUE_CAPACITY; i++) {
			TestDeck waiting = api.createDeck();
			accepted.put(waiting, pdf.requestJob(waiting));
		}
		TestDeck oneMore = api.createDeck();

		pdf.request(oneMore)
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("QUEUE_FULL"))
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "10"));

		// 받지 못한 작업은 QUEUED로 남지 않는다(남으면 화면이 끝없이 기다린다).
		Map<String, Object> rejected = jdbcTemplate.queryForMap("SELECT id, status, failure_reason FROM pdf_export WHERE deck_id = ?", oneMore.id());
		assertThat(rejected).containsEntry("status", "FAILED").containsEntry("failure_reason", "QUEUE_FULL");

		gate.countDown();
		for (Map.Entry<TestDeck, Long> job : accepted.entrySet()) {
			pdf.awaitStatus(job.getKey(), job.getValue(), "READY");
		}
		// 대기열이 비면 같은 요청이 받아들여지고, 같은 작업 행을 다시 쓴다.
		long retried = pdf.requestJob(oneMore);
		assertThat(retried).isEqualTo(((Number) rejected.get("id")).longValue());
		pdf.awaitStatus(oneMore, retried, "READY");
	}

	@Test
	void Gotenberg가_시간_상한_안에_응답하지_않으면_작업이_FAILED가_된다() throws Exception {
		// 10초 뒤에야 응답하는 가짜 Gotenberg와, 상한을 60초 대신 1초로 줄인 클라이언트. 진짜 HTTP 시간 초과가 난다.
		HttpServer slowGotenberg = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		slowGotenberg.createContext("/", exchange -> {
			try {
				Thread.sleep(Duration.ofSeconds(10));
			}
			catch (InterruptedException stopped) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		slowGotenberg.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		slowGotenberg.start();
		GotenbergClient shortTimeout = new GotenbergClient(new PdfProperties(
				URI.create("http://127.0.0.1:" + slowGotenberg.getAddress().getPort()), "http://slides-app:8080", "http://images",
				1920, 1, 5, Duration.ofSeconds(1), Duration.ofMinutes(2), Duration.ofSeconds(10), Duration.ofMinutes(5)));
		doAnswer(call -> shortTimeout.render(call.getArgument(0))).when(gotenberg).render(anyString());
		TestDeck deck = api.createDeck();
		try {
			long begin = System.nanoTime();
			long jobId = pdf.requestJob(deck);
			String done = pdf.awaitDone(deck, jobId);

			assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("FAILED");
			assertThat(JsonPath.<String>read(done, "$.failureReason")).isEqualTo("RENDER_TIMEOUT");
			// 10초를 다 기다리지 않고 상한(1초)에서 끊었다.
			assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(8));
			assertThat(JsonPath.<Map<String, Object>>read(done, "$")).doesNotContainKey("downloadUrl");
		}
		finally {
			slowGotenberg.stop(0);
		}
	}

	@Test
	void 렌더링_토큰은_한_번_쓰면_다시_쓸_수_없고_2분_뒤_만료되며_원문은_저장되지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		List<Long> ttlSeconds = new CopyOnWriteArrayList<>();
		// 가짜 크롬이 토큰을 쓰기 직전: Redis에는 토큰의 해시가 키로 있고, 2분 뒤 사라지게 되어 있다.
		beforePrint = () -> ttlSeconds.add(redis.getExpire(RenderTokens.key(tokens.getLast()), TimeUnit.SECONDS));

		long jobId = pdf.requestJob(deck);
		pdf.awaitStatus(deck, jobId, "READY");

		String token = tokens.getLast();
		assertThat(ttlSeconds).singleElement().satisfies(ttl -> assertThat(ttl).isBetween(110L, 120L));
		// 한 번 쓴 토큰으로는 다시 읽지 못한다.
		mockMvc.perform(get("/api/print").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
		assertThat(redis.hasKey(RenderTokens.key(token))).isFalse();
		// 만료는 Redis가 한다. 키가 사라진 토큰(= 만료된 토큰)도, 토큰이 없는 요청도 401이다.
		String expired = renderTokens.issue(new Grant(jobId, deck.id(), api.version(deck)));
		assertThat(redis.keys("pdf:render:*")).noneMatch(key -> key.contains(expired));
		redis.delete(RenderTokens.key(expired));
		mockMvc.perform(get("/api/print").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
			.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/print")).andExpect(status().isUnauthorized());
		// 편집 토큰으로도 읽지 못한다.
		mockMvc.perform(get("/api/print").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void 작업이_대기열에서_기다리는_동안_덱이_바뀌면_그_작업은_그리지_않고_FAILED_DECK_CHANGED가_된다() throws Exception {
		gate = new CountDownLatch(1);
		TestDeck rendering = api.createDeck();
		long renderingJob = pdf.requestJob(rendering);
		pdf.awaitStatus(rendering, renderingJob, "RENDERING");
		TestDeck deck = api.createDeck();
		long waitingJob = pdf.requestJob(deck);

		// 기다리는 동안 덱을 고친다(버전 0 → 1).
		api.addStatement(deck, "기다리는 동안 고친 문장");
		gate.countDown();

		String done = pdf.awaitDone(deck, waitingJob);
		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(done, "$.failureReason")).isEqualTo("DECK_CHANGED");
		pdf.awaitStatus(rendering, renderingJob, "READY");
		// 크롬은 앞 작업에만 한 번 떴다.
		verify(gotenberg, times(1)).render(anyString());
		// 다시 요청하면 새 버전의 작업이 생기고, 그 PDF가 만들어진다.
		long next = pdf.requestJob(deck);
		assertThat(next).isNotEqualTo(waitingJob);
		pdf.awaitStatus(deck, next, "READY");
	}

	@Test
	void 크롬이_데이터를_읽기_직전에_덱이_바뀌어도_바뀐_내용이_예전_버전의_PDF로_저장되지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		// 렌더링이 시작된 뒤(토큰은 버전 0에 묶였다), 크롬이 인쇄용 조회를 부르기 직전에 덱이 버전 1이 된다.
		beforePrint = () -> {
			try {
				api.addStatement(deck, "렌더링 도중에 고친 문장");
			}
			catch (Exception e) {
				throw new IllegalStateException(e);
			}
		};

		long jobId = pdf.requestJob(deck);
		String done = pdf.awaitDone(deck, jobId);

		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(done, "$.failureReason")).isEqualTo("DECK_CHANGED");
		assertThat(jdbcTemplate.queryForObject("SELECT file_key FROM pdf_export WHERE id = ?", String.class, jobId)).isNull();
	}

	@Test
	void 인쇄_화면이_데이터를_읽지_않고_만들어진_PDF는_READY로_저장되지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		// 토큰을 쓰지 않고 PDF만 돌려주는 크롬(빈 화면을 그린 경우).
		doAnswer(call -> FAKE_PDF).when(gotenberg).render(anyString());

		long jobId = pdf.requestJob(deck);
		String done = pdf.awaitDone(deck, jobId);

		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(done, "$.failureReason")).isEqualTo("RENDER_FAILED");
		// 쓰이지 않은 토큰은 렌더링이 끝나면 지워진다.
		assertThat(redis.keys("pdf:render:*")).isEmpty();
	}

	@Test
	void 렌더링_토큰을_만들지_못하면_작업은_RENDERING에_머물지_않고_FAILED가_되고_다시_요청하면_만들어진다() throws Exception {
		TestDeck deck = api.createDeck();
		// 첫 번째만 실패한다(Redis에 닿지 못하면 토큰을 저장할 수 없다).
		doThrow(new RedisConnectionFailureException("Redis에 닿지 못했다")).doCallRealMethod().when(renderTokens).issue(any());
		long jobId = pdf.requestJob(deck);

		String failed = pdf.awaitDone(deck, jobId);

		assertThat(JsonPath.<String>read(failed, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(failed, "$.failureReason")).isEqualTo("RENDER_FAILED");
		// 처리 스레드가 살아 있어서 같은 작업을 다시 만들 수 있다.
		long retried = pdf.requestJob(deck);
		assertThat(retried).isEqualTo(jobId);
		assertThat(JsonPath.<String>read(pdf.awaitDone(deck, retried), "$.status")).isEqualTo("READY");
	}

	@Test
	void FAILED인_작업과_같은_덱_버전으로_다시_요청하면_같은_작업_ID로_다시_만들어_READY가_된다() throws Exception {
		TestDeck deck = api.createDeck();
		// 첫 렌더링만 실패한다(크롬이 메모리 상한에 걸려 죽으면 Gotenberg가 503을 준다).
		doAnswer(call -> {
			throw HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", HttpHeaders.EMPTY, new byte[0], null);
		}).doAnswer(call -> fakeChrome(call.getArgument(0))).when(gotenberg).render(anyString());
		long jobId = pdf.requestJob(deck);
		String failed = pdf.awaitDone(deck, jobId);
		assertThat(JsonPath.<String>read(failed, "$.failureReason")).isEqualTo("RENDER_FAILED");

		long retried = pdf.requestJob(deck);

		assertThat(retried).isEqualTo(jobId);
		String done = pdf.awaitDone(deck, retried);
		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<Map<String, Object>>read(done, "$")).doesNotContainKey("failureReason");
		assertThat(api.count("pdf_export", deck.id())).isEqualTo(1);
	}

	@Test
	void 서버가_시작할_때_QUEUED와_RENDERING으로_남아_있는_작업은_FAILED_INTERRUPTED가_된다() throws Exception {
		TestDeck deck = api.createDeck();
		long queued = api.insertPdfExport(deck.id(), 100, "QUEUED");
		long rendering = api.insertPdfExport(deck.id(), 101, "RENDERING");
		long failed = api.insertPdfExport(deck.id(), 102, "FAILED");

		// 서버가 뜨면 한 번 불린다(ApplicationReadyEvent).
		pdfQueue.failInterrupted();

		for (long jobId : new long[] { queued, rendering }) {
			String job = pdf.job(deck, jobId);
			assertThat(JsonPath.<String>read(job, "$.status")).isEqualTo("FAILED");
			assertThat(JsonPath.<String>read(job, "$.failureReason")).isEqualTo("INTERRUPTED");
		}
		// 이미 끝난 작업은 건드리지 않는다.
		assertThat(JsonPath.<Map<String, Object>>read(pdf.job(deck, failed), "$")).doesNotContainKey("failureReason");
	}

	@Test
	void 다른_덱의_작업_ID로_조회하면_404_NOT_FOUND이다() throws Exception {
		TestDeck deck = api.createDeck();
		long jobId = pdf.requestJob(deck);
		pdf.awaitStatus(deck, jobId, "READY");
		TestDeck another = api.createDeck();

		mockMvc.perform(get("/api/deck/pdf/" + jobId).header(HttpHeaders.AUTHORIZATION, another.bearer()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		mockMvc.perform(get("/api/deck/pdf/" + jobId)).andExpect(status().isUnauthorized());
	}

	@Test
	void 인쇄용_조회는_이미지마다_1920_이하의_크기별_주소를_주고_슬라이드_수와_무관하게_쿼리_수가_같다() throws Exception {
		QueryCounter queries = new QueryCounter(entityManagerFactory);
		Map<Integer, Long> queriesBySlideCount = new LinkedHashMap<>();
		for (int slideCount : new int[] { 10, 100 }) {
			TestDeck deck = api.createDeckWithImages(slideCount);
			String token = renderTokens.issue(new Grant(0, deck.id(), api.version(deck)));

			queries.reset();
			String body = mockMvc.perform(get("/api/print").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.title").value("분기 보고"))
				.andExpect(jsonPath("$.slides.length()").value(slideCount))
				.andReturn()
				.getResponse()
				.getContentAsString();
			queriesBySlideCount.put(slideCount, queries.statements());

			// 사진 꽉(원본 1920): 480·1080·1920 셋. 구성원 사진(원본 800): 480 하나. 어느 것을 쓸지는 인쇄 화면이 고른다.
			List<List<Integer>> widthsByImage = JsonPath.<List<Object>>read(body, "$.images[*]")
				.stream()
				.map(image -> JsonPath.<List<Integer>>read(image, "$.variants[*].width"))
				.toList();
			assertThat(widthsByImage).isNotEmpty().containsOnly(List.of(480, 1080, 1920), List.of(480));
			// 주소는 Gotenberg 컨테이너에서 닿는 주소로 시작한다(브라우저용 주소가 아니다).
			assertThat(JsonPath.<List<String>>read(body, "$.images[*].variants[*].url")).isNotEmpty()
				.allMatch(url -> url.startsWith("http://" + TestcontainersConfiguration.HOST_FROM_CONTAINER + ":"));
		}

		System.out.println("인쇄용 조회 쿼리 수(슬라이드 수=쿼리 수): " + queriesBySlideCount);
		// 1) 덱 한 건 2) 슬라이드 전부 3) 이미지 전부 + 파일
		assertThat(queriesBySlideCount.values()).containsOnly(3L);
	}

	@Test
	void READY인_작업의_다운로드_주소로_받은_파일은_PDF이고_파일_이름이_덱_제목이다() throws Exception {
		TestDeck deck = api.createDeck("3분기 보고: 최종/진짜", "3분기 성과");
		long jobId = pdf.requestJob(deck);
		String downloadUrl = JsonPath.read(pdf.awaitDone(deck, jobId), "$.downloadUrl");

		HttpResponse<byte[]> file = HttpClient.newHttpClient()
			.send(HttpRequest.newBuilder(URI.create(downloadUrl)).build(), HttpResponse.BodyHandlers.ofByteArray());

		assertThat(file.statusCode()).isEqualTo(200);
		assertThat(file.headers().firstValue("Content-Type")).hasValue("application/pdf");
		assertThat(file.body()).isEqualTo(FAKE_PDF);
		// 한글 제목은 %XX로 적혀 있다(RFC 5987). 파일 이름에 쓸 수 없는 글자(: /)는 _가 된다.
		String disposition = file.headers().firstValue("Content-Disposition").orElseThrow();
		assertThat(disposition).startsWith("attachment;");
		assertThat(java.net.URLDecoder.decode(disposition, StandardCharsets.UTF_8)).contains("3분기 보고_ 최종_진짜.pdf");
		// 파일은 비공개 버킷에 있다. 서명 없는 주소로는 받지 못한다.
		URI unsigned = URI.create(downloadUrl.substring(0, downloadUrl.indexOf('?')));
		assertThat(HttpClient.newHttpClient().send(HttpRequest.newBuilder(unsigned).build(), HttpResponse.BodyHandlers.discarding()).statusCode())
			.isEqualTo(403);
	}

	// Issue #56: 테마는 PDF에 보이는 내용이다. 테마를 바꾸면 덱 버전이 올라서 예전 테마의 PDF가 다시 나가지 않는다(docs/acceptance.md 1절 "테마").
	@Test
	void 테마를_바꾼_뒤_요청하면_예전_테마로_만든_PDF를_주지_않고_새_작업을_만든다() throws Exception {
		TestDeck deck = api.createDeck();
		long first = pdf.requestJob(deck);
		pdf.awaitStatus(deck, first, "READY");

		api.changeTheme(deck, "DARK");
		// 200(만들어 둔 파일)이 아니라 202(새 작업)다.
		long second = pdf.requestJob(deck);

		assertThat(second).isNotEqualTo(first);
		pdf.awaitStatus(deck, second, "READY");
		assertThat(api.count("pdf_export", deck.id())).isEqualTo(2);
		verify(gotenberg, times(2)).render(anyString());
	}

	@Test
	void 인쇄용_조회는_덱의_테마를_돌려준다() throws Exception {
		TestDeck deck = api.createDeck();
		String light = renderTokens.issue(new Grant(0, deck.id(), api.version(deck)));
		mockMvc.perform(get("/api/print").header(HttpHeaders.AUTHORIZATION, "Bearer " + light))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.theme").value("LIGHT"));

		api.changeTheme(deck, "DARK");

		String dark = renderTokens.issue(new Grant(0, deck.id(), api.version(deck)));
		mockMvc.perform(get("/api/print").header(HttpHeaders.AUTHORIZATION, "Bearer " + dark))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.theme").value("DARK"));
	}

	// Issue #110: 강조할 글자 범위. 편집 조회와 공유 조회는 SlideApiTests에 있다.
	@Test
	void 인쇄용_조회는_저장한_강조를_그대로_돌려준다() throws Exception {
		TestDeck deck = api.createDeck();
		api.addSlide(deck, "STATEMENT",
				"{\"text\": \"발표까지 10분\", \"emphasis\": {\"field\": \"text\", \"start\": 0, \"end\": 2}}");
		String token = renderTokens.issue(new Grant(0, deck.id(), api.version(deck)));

		mockMvc.perform(get("/api/print").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.slides[1].content.emphasis.field").value("text"))
			.andExpect(jsonPath("$.slides[1].content.emphasis.start").value(0))
			.andExpect(jsonPath("$.slides[1].content.emphasis.end").value(2));
	}

	/**
	 * 가짜 크롬. 진짜 인쇄 화면(js/print.js)처럼 주소의 # 뒤 토큰으로 인쇄용 조회를 부른다.
	 * 조회가 실패하면 Gotenberg가 하는 대로 409를 던진다(failOnResourceHttpStatusCodes).
	 */
	private byte[] fakeChrome(String pageUrl) throws Exception {
		assertThat(pageUrl).startsWith("http://slides-app:8080/print#");
		String token = pageUrl.substring(pageUrl.indexOf('#') + 1);
		tokens.add(token);
		beforePrint.run();
		int status = mockMvc.perform(get("/api/print").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andReturn()
			.getResponse()
			.getStatus();
		if (status != 200) {
			throw HttpClientErrorException.create(HttpStatus.CONFLICT, "Conflict", HttpHeaders.EMPTY,
					("Invalid HTTP status code from resources: /api/print - " + status).getBytes(StandardCharsets.UTF_8), null);
		}
		return FAKE_PDF;
	}

}
