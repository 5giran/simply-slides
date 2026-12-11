package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.FakePixabay;
import com.simplyslides.support.FakePixabayConfiguration;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.StockApi;
import com.simplyslides.support.TestImages;

/**
 * Issue #12 완료 조건: 가져오기와 처리 대기열 (docs/acceptance.md 4절 "가져오기").
 * 동시 실행 2, 대기열 50은 운영 값 그대로다. 처리 스레드를 붙잡아 두려고 처리기를 감싼다(spy).
 * 처리 스레드에서 난 예외가 상태를 남기지 않고 빠져나가지 않는지도 여기서 본다.
 */
@Import({ TestcontainersConfiguration.class, FakePixabayConfiguration.class })
@SpringBootTest
@AutoConfigureMockMvc
class PixabayImportQueueTests {

	static final int CONCURRENCY = 2;

	static final int QUEUE_CAPACITY = 50;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	FakePixabay pixabay;

	// 실제 객체를 그대로 쓰되, 테스트가 고른 메서드만 앞에서 가로챈다.
	@MockitoSpyBean
	ImageProcessor processor;

	@MockitoSpyBean
	ImageStorage storage;

	DeckApi api;

	ImageApi images;

	StockApi stock;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
		stock = new StockApi(mockMvc);
		pixabay.reset();
		pixabay.serveImage(TestImages.jpeg(320, 240));
	}

	@Test
	void 처리_대기열이_차_있으면_503_QUEUE_FULL과_Retry_After이고_덱_이미지가_생기지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		long photoId = StockApi.newPhotoId();
		// 처리 스레드가 일을 집자마자 문 앞에서 기다리게 한다. 2개는 처리 중, 다음 50개는 대기열에 쌓인다.
		CountDownLatch gate = new CountDownLatch(1);
		doAnswer(call -> {
			gate.await();
			return call.callRealMethod();
		}).when(processor).run(anyLong(), any(Runnable.class));
		try {
			for (int i = 0; i < CONCURRENCY + QUEUE_CAPACITY; i++) {
				stock.importPhoto(deck, photoId).andExpect(status().isAccepted());
			}

			stock.importPhoto(deck, photoId)
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("QUEUE_FULL"))
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"));

			// 받지 않은 요청의 행은 남지 않았다. 내려받기는 아직 하나도 시작하지 않았다(요청 스레드는 내려받지 않는다).
			assertThat(api.count("deck_image", deck.id())).isEqualTo(CONCURRENCY + QUEUE_CAPACITY);
			assertThat(pixabay.downloads()).isEmpty();
			// 같은 사진이라 사진 조회는 한 번이었다.
			assertThat(pixabay.photoCalls()).hasSize(1);
		}
		finally {
			gate.countDown();
		}

		// 대기열이 비면 같은 요청이 다시 받아들여진다.
		await().atMost(Duration.ofSeconds(60)).until(() -> processing(deck) == 0);
		long imageId = StockApi.imageId(stock.importPhoto(deck, photoId).andExpect(status().isAccepted()));
		assertThat(JsonPath.<String>read(images.awaitDone(deck, imageId), "$.status")).isEqualTo("READY");
		// 같은 덱에 같은 사진을 여러 번 가져왔으므로 하나로 합쳐졌다.
		assertThat(api.count("deck_image", deck.id())).isEqualTo(1);
	}

	@Test
	void 내려받은_파일을_저장소에_두지_못해도_PROCESSING에_남지_않고_FAILED로_끝난다() throws Exception {
		TestDeck deck = api.createDeck();
		doThrow(new IllegalStateException("저장소 장애")).when(storage).putUpload(anyString(), any(byte[].class));

		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		// 파일의 문제가 아니라 서버 쪽 문제라서 이유는 없다(원인은 로그에 남는다).
		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(image).doesNotContain("failureReason");
	}

	@Test
	void 내려받기가_예상하지_못한_예외로_끝나도_FAILED로_끝난다() throws Exception {
		TestDeck deck = api.createDeck();
		// 가짜 이미지 서버가 응답을 만들다 죽는다(연결이 끊긴다).
		pixabay.imageServerReplies(path -> {
			throw new IllegalStateException("이미지 서버가 죽음");
		});

		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("DOWNLOAD_FAILED");
	}

	private int processing(TestDeck deck) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM deck_image WHERE deck_id = ? AND status = 'PROCESSING'",
				Integer.class, deck.id());
	}

}
