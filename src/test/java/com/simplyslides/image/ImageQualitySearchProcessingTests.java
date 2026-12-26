package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.TestImages;
import com.sksamuel.scrimage.ImmutableImage;

/**
 * Issue #20 완료 조건: 품질 탐색을 켠 채로 처리 흐름 전체가 돈다 (docs/acceptance.md 3절 "품질 탐색").
 * 탐색은 변환기 안에서 돌고 스레드를 따로 만들지 않는다. 그래서 동시 실행 수, 대기열, 시간 상한(ImageQueueTests)이 그대로 적용된다.
 * 어느 품질을 고르는지는 ImageQualitySearchTests가 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "app.image.quality-search.enabled=true")
@AutoConfigureMockMvc
class ImageQualitySearchProcessingTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	final HttpClient http = HttpClient.newHttpClient();

	@Test
	void 품질_탐색을_켜도_JPEG_4000x3000이_READY가_되고_크기별_WebP_세_개가_생긴다() throws Exception {
		TestDeck deck = new DeckApi(mockMvc, jdbcTemplate).createDeck();

		String image = new ImageApi(mockMvc).process(deck, TestImages.jpeg(4000, 3000), "image/jpeg");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		List<Integer> widths = JsonPath.read(image, "$.variants[*].width");
		List<String> urls = JsonPath.read(image, "$.variants[*].url");
		assertThat(widths).containsExactly(480, 1080, 1920);
		for (int i = 0; i < widths.size(); i++) {
			HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(URI.create(urls.get(i))).build(),
					HttpResponse.BodyHandlers.ofByteArray());
			assertThat(response.statusCode()).isEqualTo(200);
			byte[] webp = response.body();
			assertThat(new String(webp, 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
			assertThat(ImmutableImage.loader().fromBytes(webp).width).isEqualTo(widths.get(i));
		}
	}

}
