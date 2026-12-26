package com.simplyslides.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * Issue #13 완료 조건: 보안 헤더 (docs/acceptance.md 8절).
 * 화면이 이 정책 아래에서 실제로 동작하는지(막히는 것이 없는지)는 브라우저로 확인한다(docs/verification.md).
 * 화면 파일에 인라인 스크립트·스타일과 외부 주소가 없다는 것은 StaticPagesTests가 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SecurityHeadersTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	StorageProperties storage;

	@Value("${app.image.public-base-url}")
	String imagePublicBaseUrl;

	@Value("${app.pdf.image-base-url}")
	String printImageBaseUrl;

	@Test
	void 모든_응답에_Referrer_Policy_no_referrer와_Content_Security_Policy_헤더가_있다() throws Exception {
		TestDeck deck = new DeckApi(mockMvc, jdbcTemplate).createDeck();
		String newDeck = "{\"title\": \"덱\", \"coverTitle\": \"표지\"}";
		String sharedETag = mockMvc.perform(get("/api/p/{shareToken}", deck.shareToken())).andReturn().getResponse().getHeader(HttpHeaders.ETAG);
		// 화면, 정적 파일, API의 성공 응답과 에러 응답. 뒤의 숫자는 기대하는 상태 코드다.
		Map<MockHttpServletRequestBuilder, Integer> requests = new LinkedHashMap<>();
		requests.put(get("/"), 200);
		requests.put(get("/index.html"), 200);
		requests.put(get("/e"), 200);
		requests.put(get("/p/{shareToken}", deck.shareToken()), 200);
		requests.put(get("/print"), 200);
		requests.put(get("/js/edit.js"), 200);
		requests.put(get("/css/app.css"), 200);
		requests.put(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()), 200);
		requests.put(get("/api/p/{shareToken}", deck.shareToken()), 200);
		requests.put(post("/api/decks").contentType(MediaType.APPLICATION_JSON).content(newDeck), 201);
		requests.put(get("/api/p/{shareToken}", deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, sharedETag), 304);
		requests.put(post("/api/decks").contentType(MediaType.APPLICATION_JSON).content("{}"), 400);
		requests.put(get("/api/deck"), 401);
		requests.put(get("/api/print"), 401);
		requests.put(get("/api/p/no-such-token"), 404);
		requests.put(get("/no-such-page"), 404);
		requests.put(post("/api/deck/pdf"), 401);
		requests.put(get("/api/stock-photos").param("query", "cat").header(HttpHeaders.AUTHORIZATION, deck.bearer()), 200);
		requests.put(get("/api/stock-photos").param("query", "cat"), 401);

		for (Map.Entry<MockHttpServletRequestBuilder, Integer> request : requests.entrySet()) {
			MockHttpServletResponse response = mockMvc.perform(request.getKey()).andReturn().getResponse();
			String what = response.getStatus() + " " + request.getKey().buildRequest(null).getRequestURI();

			assertThat(response.getStatus()).as(what).isEqualTo(request.getValue());
			assertThat(response.getHeaders("Referrer-Policy")).as(what).containsExactly("no-referrer");
			assertThat(response.getHeaders("Content-Security-Policy")).as(what).hasSize(1);
			assertThat(response.getHeader("Content-Security-Policy")).as(what).contains("script-src 'self'");
		}
	}

	@Test
	void 정책은_설정의_이미지_주소와_소재_미리보기_주소와_업로드_주소를_출처로_연다() throws Exception {
		String policy = mockMvc.perform(get("/")).andReturn().getResponse().getHeader("Content-Security-Policy");

		URI images = URI.create(imagePublicBaseUrl);
		URI uploads = storage.presignEndpoint();
		// PDF 인쇄 화면은 사진을 fetch로 읽는다(js/print-photos.js).
		URI printImages = URI.create(printImageBaseUrl);
		assertThat(policy).contains("img-src 'self' blob: " + images.getScheme() + "://" + images.getAuthority())
			// 무료 소재 검색 결과의 미리보기(Pixabay)
			.contains(" https://cdn.pixabay.com https://pixabay.com;")
			.contains("connect-src 'self' " + uploads.getScheme() + "://" + uploads.getAuthority() + " "
					+ printImages.getScheme() + "://" + printImages.getAuthority() + ";")
			.contains("default-src 'self'")
			.contains("frame-ancestors 'none'")
			.doesNotContain("unsafe-inline");
	}

}
