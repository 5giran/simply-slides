package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.TestImages;

/**
 * Issue #10 완료 조건: 같은 파일은 한 번만 저장·변환한다 (docs/acceptance.md 3절 "중복 처리").
 * 변환이 몇 번 불렸는지 세려고 변환기를 감싼다(spy).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ImageDedupeTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@MockitoSpyBean
	ImageConverter converter;

	DeckApi api;

	ImageApi images;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
	}

	@Test
	void 같은_사진을_두_덱에_올리면_image_file_행은_1개이고_두_번째는_WebP_변환을_다시_하지_않는다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck first = api.createDeck();
		TestDeck second = api.createDeck();

		String firstImage = images.process(first, photo, "image/jpeg");
		String secondImage = images.process(second, photo, "image/jpeg");

		assertThat(JsonPath.<String>read(firstImage, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<String>read(secondImage, "$.status")).isEqualTo("READY");
		assertThat(fileRows(photo)).isEqualTo(1);
		verify(converter, times(1)).convert(any());
		// 두 덱이 같은 파일 주소를 쓴다. 덱 이미지 ID는 덱마다 따로다.
		assertThat(JsonPath.<List<String>>read(secondImage, "$.variants[*].url"))
			.isEqualTo(JsonPath.<List<String>>read(firstImage, "$.variants[*].url"));
		assertThat(JsonPath.<Integer>read(secondImage, "$.id")).isNotEqualTo(JsonPath.<Integer>read(firstImage, "$.id"));
	}

	@Test
	void 같은_사진을_두_덱에서_동시에_처리해도_image_file_행은_1개이고_두_덱_이미지_모두_READY다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck first = api.createDeck();
		TestDeck second = api.createDeck();
		// 두 처리가 모두 "이 해시의 파일이 아직 없다"를 확인하고 변환에 들어온 뒤에야 함께 진행시킨다.
		// 그래야 파일 행을 넣을 때 반드시 한쪽이 유니크 키에 걸린다.
		CyclicBarrier bothConverting = new CyclicBarrier(2);
		doAnswer(call -> {
			bothConverting.await(10, TimeUnit.SECONDS);
			return call.callRealMethod();
		}).when(converter).convert(any());
		long firstId = images.upload(first, photo, "image/jpeg");
		long secondId = images.upload(second, photo, "image/jpeg");

		images.complete(first, firstId);
		images.complete(second, secondId);

		assertThat(JsonPath.<String>read(images.awaitDone(first, firstId), "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<String>read(images.awaitDone(second, secondId), "$.status")).isEqualTo("READY");
		verify(converter, times(2)).convert(any());
		assertThat(fileRows(photo)).isEqualTo(1);
	}

	@Test
	void 같은_사진을_같은_덱에_두_번_올리면_이_덱에서_쓴_이미지_목록에_한_번만_나온다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck deck = api.createDeck();
		String firstImage = images.process(deck, photo, "image/jpeg");
		int firstId = JsonPath.read(firstImage, "$.id");

		long secondId = images.upload(deck, photo, "image/jpeg");
		images.complete(deck, secondId);
		String secondImage = images.awaitDone(deck, secondId);

		// 두 번째 ID로 물으면 먼저 있던 이미지가 온다. 화면은 응답의 id를 슬라이드에 쓴다.
		assertThat(JsonPath.<String>read(secondImage, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<Integer>read(secondImage, "$.id")).isEqualTo(firstId);
		assertThat(JsonPath.<List<Integer>>read(images.list(deck), "$[*].id")).containsExactly(firstId);
		verify(converter, times(1)).convert(any());
	}

	private int fileRows(byte[] photo) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM image_file WHERE content_hash = ?", Integer.class,
				ImageProcessor.sha256Hex(photo));
	}

}
