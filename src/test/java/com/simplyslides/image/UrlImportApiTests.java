package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.FakeInternet;
import com.simplyslides.support.FakeInternetConfiguration;
import com.simplyslides.support.FakeWeb;
import com.simplyslides.support.FakeWeb.Reply;
import com.simplyslides.support.FakeWeb.Request;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.TestImages;
import com.simplyslides.support.UrlImportApi;

/**
 * Issue #17 완료 조건: URL로 이미지 가져오기 (docs/acceptance.md 5절).
 * 가짜 웹 서버가 사용자가 준 주소의 서버 역할을 한다. 이 컴퓨터(루프백)에 떠 있어서 운영 코드의 주소 검사로는 닿을 수 없다.
 * 그래서 가짜 인터넷이 "images.example.com → 공개 IP 93.184.216.34"로 풀어 주고, 그 IP로 가는 연결만 가짜 웹 서버에 꽂는다.
 * 주소를 검사하는 규칙은 운영 코드 그대로 돈다. 내려받은 뒤의 처리는 실제 코드와 실제 MySQL·Redis·MinIO를 거친다.
 * 읽기 시간 상한만 줄였다(10초 → 1초). 크기 상한(20MB)과 리다이렉트 수(3)는 운영 값 그대로다.
 */
@Import({ TestcontainersConfiguration.class, FakeInternetConfiguration.class })
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class UrlImportApiTests {

	static final int MB = 1024 * 1024;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	FakeInternet internet;

	@Autowired
	FakeWeb web;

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
		web.serve(TestImages.jpeg(1280, 720));
	}

	@Test
	void 정상_이미지_주소는_202이고_업로드와_같은_처리를_거쳐_READY가_된다() throws Exception {
		long imageId = UrlImportApi.imageId(urls.importUrl(deck, "http://images.example.com/photos/cat.jpg")
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.status").value("PROCESSING"))
			.andExpect(jsonPath("$.source").value("URL")));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<String>read(image, "$.source")).isEqualTo("URL");
		// 업로드와 같은 처리: 크기를 읽었고, 보여 줄 파일의 주소가 있다.
		assertThat(JsonPath.<Integer>read(image, "$.width")).isEqualTo(1280);
		assertThat(JsonPath.<Integer>read(image, "$.height")).isEqualTo(720);
		assertThat(JsonPath.<String>read(image, "$.variants[0].url")).isNotBlank();
		assertThat(web.requests()).containsExactly(new Request("images.example.com", "/photos/cat.jpg"));
		assertThat(internet.connections()).containsExactly(UrlImportApi.PUBLIC_IP + ":80");
	}

	@Test
	void 가져온_주소는_DB와_응답에_없고_로그에는_호스트까지만_남는다(CapturedOutput output) throws Exception {
		// 주소의 쿼리에 서명이나 토큰이 들어 있는 경우.
		String url = "http://images.example.com/private/album/cat.jpg?token=SECRET-SIGNATURE-1234";

		String accepted = urls.importUrl(deck, url).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
		long imageId = ((Number) JsonPath.read(accepted, "$.id")).longValue();
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(accepted + image + images.list(deck)).doesNotContain("images.example.com", "SECRET-SIGNATURE-1234");
		assertThat(jdbcTemplate.queryForMap("SELECT source, source_url, author_name, author_url FROM deck_image WHERE id = ?", imageId))
			.containsEntry("source", "URL")
			.containsEntry("source_url", null)
			.containsEntry("author_name", null)
			.containsEntry("author_url", null);
		assertThat(output.getAll()).contains("http://images.example.com")
			.doesNotContain("SECRET-SIGNATURE-1234", "/private/album");
	}

	@Test
	void 실패한_가져오기의_로그에도_호스트까지만_남는다(CapturedOutput output) throws Exception {
		web.replies(request -> Reply.status(404));

		String image = importAndAwait("http://images.example.com/private/album/cat.jpg?token=SECRET-SIGNATURE-5678");

		assertFailed(image, "DOWNLOAD_FAILED");
		assertThat(output.getAll()).contains("http://images.example.com", "HTTP 404")
			.doesNotContain("SECRET-SIGNATURE-5678", "/private/album");
	}

	@ParameterizedTest
	@ValueSource(strings = { "ftp://images.example.com/cat.jpg", "file:///etc/passwd",
			// 호스트 없음, user@host, 기본 포트가 아님, 읽을 수 없는 주소
			"http:///cat.jpg", "images.example.com/cat.jpg", "http://user:pw@images.example.com/cat.jpg",
			"http://images.example.com@169.254.169.254/latest/meta-data/", "http://images.example.com:8080/cat.jpg",
			"https://images.example.com:8443/cat.jpg", "http://images.example.com/a b.jpg",
			// 127.0.0.1을 줄여 쓴 표기
			"http://127.1/", "http://0x7f.0.0.1/" })
	void 주소의_형식이_틀리면_400_VALIDATION_FAILED이고_덱_이미지가_생기지_않으며_이름을_풀지도_접속하지도_않는다(String url)
			throws Exception {
		urls.importUrl(deck, url)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
			.andExpect(jsonPath("$.violations[0].field").value("url"))
			.andExpect(jsonPath("$.violations[0].reason").value("INVALID"));

		assertNothingHappened();
	}

	@Test
	void 주소가_없거나_비었거나_2000자를_넘으면_400_VALIDATION_FAILED다() throws Exception {
		mockMvc
			.perform(post("/api/deck/images/url").header("Authorization", deck.bearer())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
			.andExpect(jsonPath("$.violations[0].field").value("url"))
			.andExpect(jsonPath("$.violations[0].reason").value("REQUIRED"));
		urls.importUrl(deck, "   ")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.violations[0].reason").value("REQUIRED"));
		String prefix = "http://images.example.com/";
		urls.importUrl(deck, prefix + "a".repeat(2001 - prefix.length()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.violations[0].field").value("url"))
			.andExpect(jsonPath("$.violations[0].reason").value("TOO_LONG"));

		assertNothingHappened();

		// 딱 2,000자는 받는다.
		urls.importUrl(deck, prefix + "a".repeat(2000 - prefix.length())).andExpect(status().isAccepted());
	}

	@Test
	void 편집_토큰_없이_요청하면_401이다() throws Exception {
		mockMvc
			.perform(post("/api/deck/images/url").contentType(MediaType.APPLICATION_JSON)
				.content("{\"url\": \"http://images.example.com/cat.jpg\"}"))
			.andExpect(status().isUnauthorized());

		assertNothingHappened();
	}

	@Test
	void 덱_이미지가_300장이면_400_DECK_LIMIT_EXCEEDED이고_서버는_어디에도_접속하지_않는다() throws Exception {
		for (int i = 0; i < 300; i++) {
			api.insertDeckImage(deck.id(), null, "READY");
		}

		urls.importUrl(deck, "http://images.example.com/cat.jpg")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DECK_LIMIT_EXCEEDED"));

		assertThat(api.count("deck_image", deck.id())).isEqualTo(300);
		assertThat(internet.lookups()).isEmpty();
		assertThat(internet.connections()).isEmpty();
	}

	// 요청은 202로 받는다. 내부 주소인지는 이름을 풀어 봐야 알고, 이름 풀이는 요청 스레드에서 하지 않는다.
	@ParameterizedTest
	@ValueSource(strings = { "http://127.0.0.1/admin", "http://localhost/admin", "http://10.0.0.1/", "http://192.168.0.1/",
			"http://169.254.169.254/latest/meta-data/", "http://[::1]/", "http://[fc00::1]/", "http://[::ffff:127.0.0.1]/",
			"http://0.0.0.0/", "https://127.0.0.1/",
			// 127.0.0.1과 192.168.0.1을 10진수 하나로 쓴 표기. 글자로는 IP처럼 보이지 않지만 풀면 내부 주소다.
			"http://2130706433/", "http://3232235521/" })
	void 이_컴퓨터와_내부망을_가리키는_주소는_BLOCKED_ADDRESS로_끝나고_연결하지_않는다(String url) throws Exception {
		// 가짜 인터넷에서도 localhost는 이 컴퓨터다.
		internet.name("localhost", "127.0.0.1");

		String image = importAndAwait(url);

		assertFailed(image, "BLOCKED_ADDRESS");
		assertThat(internet.connections()).isEmpty();
		assertThat(web.requests()).isEmpty();
	}

	@Test
	void 공개_도메인처럼_보여도_내부_주소로_풀리면_BLOCKED_ADDRESS로_끝난다() throws Exception {
		internet.name("cdn.attacker.example", "10.0.0.5");

		String image = importAndAwait("https://cdn.attacker.example/logo.png");

		assertFailed(image, "BLOCKED_ADDRESS");
		assertThat(internet.lookups()).containsExactly("cdn.attacker.example");
		assertThat(internet.connections()).isEmpty();
	}

	@Test
	void 공개_주소가_메타데이터_주소로_리다이렉트하면_리다이렉트_단계에서_BLOCKED_ADDRESS로_실패한다() throws Exception {
		web.replies(request -> Reply.redirect("http://169.254.169.254/latest/meta-data/iam/security-credentials/"));

		String image = importAndAwait("http://images.example.com/cat.jpg");

		assertFailed(image, "BLOCKED_ADDRESS");
		// 처음 주소에는 연결했다. 옮겨 갈 주소에는 연결을 시도하지도 않았다.
		assertThat(internet.connections()).containsExactly(UrlImportApi.PUBLIC_IP + ":80");
	}

	@Test
	void 공개_주소가_내부_주소로_풀리는_이름으로_리다이렉트해도_BLOCKED_ADDRESS로_실패한다() throws Exception {
		internet.name("internal.attacker.example", "192.168.0.10");
		web.replies(request -> Reply.redirect("http://internal.attacker.example/admin"));

		String image = importAndAwait("http://images.example.com/cat.jpg");

		assertFailed(image, "BLOCKED_ADDRESS");
		assertThat(internet.lookups()).containsExactly("images.example.com", "internal.attacker.example");
		assertThat(internet.connections()).containsExactly(UrlImportApi.PUBLIC_IP + ":80");
	}

	@Test
	void 리다이렉트가_3번이면_따라가서_READY가_된다() throws Exception {
		byte[] jpeg = TestImages.jpeg(640, 480);
		web.replies(request -> switch (request.target()) {
			case "/1" -> Reply.redirect("/2");
			case "/2" -> Reply.redirect("http://images.example.com/3");
			case "/3" -> Reply.redirect("final.jpg");
			default -> Reply.image(jpeg);
		});

		String image = importAndAwait("http://images.example.com/1");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(web.requests()).extracting(Request::target).containsExactly("/1", "/2", "/3", "/final.jpg");
		// 옮겨 갈 때마다 이름을 다시 풀고 다시 검사했다.
		assertThat(internet.lookups()).hasSize(4).containsOnly("images.example.com");
	}

	@Test
	void 리다이렉트가_4번_이어지면_DOWNLOAD_FAILED이다() throws Exception {
		web.replies(request -> Reply.redirect("/again"));

		String image = importAndAwait("http://images.example.com/start");

		assertFailed(image, "DOWNLOAD_FAILED");
		// 처음 1번 + 따라간 3번. 네 번째 리다이렉트는 따라가지 않았다.
		assertThat(web.requests()).hasSize(4);
	}

	@ParameterizedTest
	@ValueSource(strings = { "ftp://images.example.com/cat.jpg", "file:///etc/passwd", "http://images.example.com:8080/cat.jpg",
			"http://user@images.example.com/cat.jpg" })
	void 리다이렉트가_옮겨_간_주소의_형식이_틀리면_DOWNLOAD_FAILED이다(String location) throws Exception {
		web.replies(request -> Reply.redirect(location));

		String image = importAndAwait("http://images.example.com/cat.jpg");

		assertFailed(image, "DOWNLOAD_FAILED");
		assertThat(internet.connections()).containsExactly(UrlImportApi.PUBLIC_IP + ":80");
	}

	@Test
	void 응답이_20MB를_넘으면_DOWNLOAD_FAILED이다_Content_Length가_정직해도() throws Exception {
		web.replies(request -> Reply.image(new byte[20 * MB + 1]));

		assertFailed(importAndAwait("http://images.example.com/big.jpg"), "DOWNLOAD_FAILED");
	}

	@Test
	void 길이를_말하지_않고_끝없이_보내는_응답은_20MB까지만_읽고_DOWNLOAD_FAILED이다() throws Exception {
		web.replies(request -> Reply.neverEnding());

		String image = importAndAwait("http://images.example.com/endless.jpg");

		assertFailed(image, "DOWNLOAD_FAILED");
		// 서버는 받는 쪽이 끊을 때까지 보냈다. 20MB를 넘자 끊었다(운영체제의 소켓 버퍼만큼은 더 보낼 수 있다).
		assertThat(web.bytesSent()).isBetween(20L * MB, 28L * MB);
	}

	@Test
	void 읽기가_시간_상한을_넘으면_DOWNLOAD_FAILED이다() throws Exception {
		byte[] jpeg = TestImages.jpeg(640, 480);
		web.replies(request -> Reply.image(jpeg).after(FakeInternetConfiguration.TOO_SLOW));

		assertFailed(importAndAwait("http://images.example.com/slow.jpg"), "DOWNLOAD_FAILED");
	}

	@Test
	void 응답이_200이_아니면_DOWNLOAD_FAILED이다() throws Exception {
		web.replies(request -> Reply.status(500));

		assertFailed(importAndAwait("http://images.example.com/cat.jpg"), "DOWNLOAD_FAILED");
	}

	@Test
	void 풀리지_않는_이름과_아무도_듣지_않는_주소는_DOWNLOAD_FAILED이다() throws Exception {
		assertFailed(importAndAwait("http://no-such-host.example.com/cat.jpg"), "DOWNLOAD_FAILED");

		// 공개 IP로 풀리지만 그 IP에 서버가 없다(연결 거부).
		internet.name("down.example.com", "198.41.0.4");
		assertFailed(importAndAwait("http://down.example.com/cat.jpg"), "DOWNLOAD_FAILED");
	}

	@Test
	void Content_Type은_image_png인데_내용이_HTML이면_UNSUPPORTED_FORMAT이다() throws Exception {
		web.replies(request -> Reply.of("image/png",
				"<!doctype html><html><body>이미지가 아닙니다</body></html>".getBytes(StandardCharsets.UTF_8)));

		assertFailed(importAndAwait("http://images.example.com/fake.png"), "UNSUPPORTED_FORMAT");
	}

	@Test
	void Content_Type이_text_html이어도_내용이_이미지면_READY가_된다_머리글이_아니라_파일을_본다() throws Exception {
		web.replies(request -> Reply.of("text/html", TestImages.png(400, 300)));

		String image = importAndAwait("http://images.example.com/photo");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
	}

	@Test
	void 픽셀_수가_상한을_넘는_이미지는_업로드와_같은_이유로_실패한다() throws Exception {
		// 파일은 작지만 펼치면 큰 이미지(압축 폭탄). 20000 x 20000 = 4억 픽셀.
		byte[] bomb = TestImages.hugePng(20000, 20000);
		web.replies(request -> Reply.of("image/png", bomb));

		assertFailed(importAndAwait("http://images.example.com/bomb.png"), "PIXEL_LIMIT_EXCEEDED");
	}

	private String importAndAwait(String url) throws Exception {
		long imageId = UrlImportApi.imageId(urls.importUrl(deck, url).andExpect(status().isAccepted()));
		return images.awaitDone(deck, imageId);
	}

	private static void assertFailed(String image, String reason) {
		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo(reason);
	}

	private void assertNothingHappened() {
		assertThat(api.count("deck_image", deck.id())).isZero();
		assertThat(internet.lookups()).isEmpty();
		assertThat(internet.connections()).isEmpty();
	}

}
