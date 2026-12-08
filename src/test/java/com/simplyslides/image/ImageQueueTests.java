package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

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
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.TestImages;

/**
 * Issue #9 완료 조건: 처리 대기열과 타임아웃 (docs/acceptance.md 3절 "처리 대기열").
 * 동시 실행 2, 대기열 50은 운영 값 그대로다. 처리 스레드를 원하는 만큼 붙잡아 두려고 처리기를 감싼다(spy).
 * 타임아웃만 30초 대신 2초로 줄였다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "app.image.processing.timeout=2s")
@AutoConfigureMockMvc
class ImageQueueTests {

	static final int CONCURRENCY = 2;

	static final int QUEUE_CAPACITY = 50;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	// 실제 객체를 그대로 쓰되, 테스트가 고른 메서드만 앞에서 가로챈다.
	@MockitoSpyBean
	ImageProcessor processor;

	@MockitoSpyBean
	ImageStorage storage;

	DeckApi api;

	ImageApi images;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
	}

	@Test
	void 동시_실행_2와_대기열_50이_모두_차면_503_QUEUE_FULL과_Retry_After가_오고_대기열이_비면_같은_알림이_202다()
			throws Exception {
		TestDeck deck = api.createDeck();
		// 처리 스레드가 일을 집자마자 문 앞에서 기다리게 한다. 2개는 처리 중, 다음 50개는 대기열에 쌓인다.
		CountDownLatch gate = new CountDownLatch(1);
		doAnswer(call -> {
			gate.await();
			return call.callRealMethod();
		}).when(processor).run(anyLong());
		List<Long> accepted = new ArrayList<>();
		for (int i = 0; i < CONCURRENCY + QUEUE_CAPACITY; i++) {
			accepted.add(images.upload(deck, TestImages.png(40, 30), "image/png"));
		}
		long oneMore = images.upload(deck, TestImages.png(40, 30), "image/png");
		try {
			for (long imageId : accepted) {
				complete(deck, imageId).andExpect(status().isAccepted());
			}

			complete(deck, oneMore).andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("QUEUE_FULL"))
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"));
			// 받지 않은 이미지는 UPLOADING으로 남는다. 올린 파일도 그대로다.
			assertThat(statusOf(deck, oneMore)).isEqualTo("UPLOADING");
		}
		finally {
			gate.countDown();
		}

		// 대기열이 비면 같은 완료 알림을 다시 보내서 처리한다.
		for (long imageId : accepted) {
			assertThat(JsonPath.<String>read(images.awaitDone(deck, imageId), "$.status")).isEqualTo("READY");
		}
		complete(deck, oneMore).andExpect(status().isAccepted());
		assertThat(JsonPath.<String>read(images.awaitDone(deck, oneMore), "$.status")).isEqualTo("READY");
	}

	@Test
	void 처리가_시간_상한을_넘으면_FAILED이고_이유가_PROCESSING_TIMEOUT이다() throws Exception {
		TestDeck deck = api.createDeck();
		// 내려받기가 10초 걸리는 상황(저장소가 느리거나, 변환이 끝나지 않는 경우와 같다).
		AtomicBoolean interrupted = new AtomicBoolean();
		doAnswer(call -> {
			try {
				Thread.sleep(Duration.ofSeconds(10));
			}
			catch (InterruptedException e) {
				interrupted.set(true);
				throw e;
			}
			return call.callRealMethod();
		}).when(storage).download(anyString());
		long imageId = images.upload(deck, TestImages.png(40, 30), "image/png");

		long begin = System.nanoTime();
		images.complete(deck, imageId);
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("PROCESSING_TIMEOUT");
		// 10초를 다 기다리지 않고 상한(2초)에서 끊었고, 일하던 스레드는 인터럽트되어 멈췄다.
		assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(8));
		await().atMost(Duration.ofSeconds(2)).untilTrue(interrupted);
	}

	// 완료 알림은 여러 번 보내도 한 번만 처리된다(화면의 재전송, 두 번 누르기).
	@Test
	void 이미_넘어간_이미지에_완료_알림을_다시_보내면_아무_일도_없고_지금_상태가_온다() throws Exception {
		TestDeck deck = api.createDeck();
		long imageId = images.upload(deck, TestImages.png(40, 30), "image/png");
		images.complete(deck, imageId);
		images.awaitDone(deck, imageId);

		complete(deck, imageId).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("READY"));

		org.mockito.Mockito.verify(processor, org.mockito.Mockito.times(1)).run(imageId);
	}

	private ResultActions complete(TestDeck deck, long imageId) throws Exception {
		return mockMvc
			.perform(post("/api/deck/images/" + imageId + "/complete").header(HttpHeaders.AUTHORIZATION, deck.bearer()));
	}

	private String statusOf(TestDeck deck, long imageId) throws Exception {
		return JsonPath.read(images.image(deck, imageId), "$.status");
	}

}
