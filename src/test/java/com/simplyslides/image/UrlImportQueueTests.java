package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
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
import com.simplyslides.support.FakeInternet;
import com.simplyslides.support.FakeInternetConfiguration;
import com.simplyslides.support.FakeWeb;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.TestImages;
import com.simplyslides.support.UrlImportApi;
import com.simplyslides.urlimport.UrlImageDownloader;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * Issue #17 완료 조건: URL 가져오기 대기열 (docs/acceptance.md 5절 "대기열과 횟수").
 * 동시 실행 2, 대기 10은 운영 값 그대로다. 내려받기를 붙잡아 두려고 내려받는 객체를 감싼다(spy).
 * 내려받는 스레드에서 난 예외가 상태를 남기지 않고 빠져나가지 않는지도 여기서 본다.
 */
@Import({ TestcontainersConfiguration.class, FakeInternetConfiguration.class })
@SpringBootTest
@AutoConfigureMockMvc
class UrlImportQueueTests {

	static final int CONCURRENCY = 2;

	static final int QUEUE_CAPACITY = 10;

	static final String URL = "http://images.example.com/cat.jpg";

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	FakeInternet internet;

	@Autowired
	FakeWeb web;

	@Autowired
	S3Client s3;

	// 실제 객체를 그대로 쓰되, 테스트가 고른 메서드만 앞에서 가로챈다.
	@MockitoSpyBean
	UrlImageDownloader downloader;

	@MockitoSpyBean
	ImageStorage storage;

	@MockitoSpyBean
	ImageProcessingQueue processingQueue;

	DeckApi api;

	ImageApi images;

	UrlImportApi urls;

	TestDeck deck;

	@BeforeEach
	void setUp() throws Exception {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
		urls = new UrlImportApi(mockMvc);
		deck = api.createDeck();
		UrlImportApi.connect(internet, web);
		web.serve(TestImages.jpeg(320, 240));
	}

	@Test
	void URL_가져오기_대기열이_모두_차면_503_QUEUE_FULL과_Retry_After이고_덱_이미지가_생기지_않는다_자리가_나면_다시_받는다()
			throws Exception {
		// 내려받는 스레드가 일을 집자마자 문 앞에서 기다리게 한다. 2개는 내려받는 중, 다음 10개는 대기열에 쌓인다.
		CountDownLatch gate = new CountDownLatch(1);
		doAnswer(call -> {
			gate.await();
			return call.callRealMethod();
		}).when(downloader).download(any(URI.class));
		try {
			for (int i = 0; i < CONCURRENCY + QUEUE_CAPACITY; i++) {
				urls.importUrl(deck, URL).andExpect(status().isAccepted());
			}

			urls.importUrl(deck, URL)
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("QUEUE_FULL"))
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"));

			// 받지 않은 요청의 행은 남지 않았다. 요청 스레드는 이름을 풀지도 접속하지도 않았다.
			assertThat(api.count("deck_image", deck.id())).isEqualTo(CONCURRENCY + QUEUE_CAPACITY);
			assertThat(internet.lookups()).isEmpty();
		}
		finally {
			gate.countDown();
		}

		// 대기열이 비면 같은 요청이 다시 받아들여진다.
		await().atMost(Duration.ofSeconds(60)).until(() -> processing(deck) == 0);
		long imageId = UrlImportApi.imageId(urls.importUrl(deck, URL).andExpect(status().isAccepted()));
		assertThat(JsonPath.<String>read(images.awaitDone(deck, imageId), "$.status")).isEqualTo("READY");
	}

	@Test
	void 느린_주소가_URL_가져오기_자리를_모두_차지한_동안에도_업로드한_이미지는_처리되어_READY가_된다() throws Exception {
		CountDownLatch gate = new CountDownLatch(1);
		CountDownLatch bothBusy = new CountDownLatch(CONCURRENCY);
		doAnswer(call -> {
			bothBusy.countDown();
			gate.await();
			return call.callRealMethod();
		}).when(downloader).download(any(URI.class));
		try {
			for (int i = 0; i < CONCURRENCY; i++) {
				urls.importUrl(deck, URL).andExpect(status().isAccepted());
			}
			// 내려받는 스레드 2개가 모두 붙잡혔다.
			bothBusy.await();

			// 이미지 처리는 다른 대기열이라 그대로 돈다.
			String uploaded = images.process(deck, TestImages.jpeg(640, 480), "image/jpeg");

			assertThat(JsonPath.<String>read(uploaded, "$.status")).isEqualTo("READY");
			assertThat(gate.getCount()).isEqualTo(1);
		}
		finally {
			gate.countDown();
		}
		await().atMost(Duration.ofSeconds(60)).until(() -> processing(deck) == 0);
	}

	@Test
	void 내려받기가_예상하지_못한_예외로_끝나도_PROCESSING에_남지_않고_FAILED로_끝난다() throws Exception {
		doThrow(new IllegalStateException("예상하지 못한 버그")).when(downloader).download(any(URI.class));

		String image = importAndAwait();

		// 주소의 문제도 파일의 문제도 아니라서 이유는 없다(원인은 로그에 남는다).
		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(image).doesNotContain("failureReason");
	}

	@Test
	void 받은_파일을_저장소에_두지_못해도_PROCESSING에_남지_않고_FAILED로_끝난다() throws Exception {
		doThrow(new IllegalStateException("저장소 장애")).when(storage).putUpload(anyString(), any(byte[].class));

		String image = importAndAwait();

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(image).doesNotContain("failureReason");
	}

	@Test
	void 다_받았는데_이미지_처리_대기열이_가득_차_있으면_FAILED로_끝나고_받은_파일은_지운다() throws Exception {
		doReturn(false).when(processingQueue).submit(anyLong());

		long imageId = UrlImportApi.imageId(urls.importUrl(deck, URL).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(image).doesNotContain("failureReason");
		// 내려받기는 했다. 처리하지 못한 파일이 저장소에 남지 않았다.
		assertThat(web.requests()).hasSize(1);
		org.assertj.core.api.Assertions
			.assertThatThrownBy(() -> s3
				.headObject(head -> head.bucket(TestcontainersConfiguration.PRIVATE_BUCKET).key(ImageStorage.uploadKey(imageId))))
			.isInstanceOf(NoSuchKeyException.class);
	}

	private String importAndAwait() throws Exception {
		long imageId = UrlImportApi.imageId(urls.importUrl(deck, URL).andExpect(status().isAccepted()));
		return images.awaitDone(deck, imageId);
	}

	private int processing(TestDeck deck) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM deck_image WHERE deck_id = ? AND status = 'PROCESSING'",
				Integer.class, deck.id());
	}

}
