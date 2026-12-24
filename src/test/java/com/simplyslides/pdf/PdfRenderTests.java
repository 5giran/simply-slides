package com.simplyslides.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.TestSocketUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.HttpClientErrorException;
import org.testcontainers.Testcontainers;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.PdfApi;
import com.simplyslides.support.TestImages;

/**
 * Issue #14 완료 조건 가운데 진짜 크롬으로 그려야 알 수 있는 것 (docs/acceptance.md 7절).
 * 운영과 같은 경로를 그대로 거친다: Gotenberg 컨테이너의 크롬이 앱의 /print#{렌더링 토큰}을 열고
 * → 그 화면이 GET /api/print로 데이터를 받고 → 글꼴과 이미지(MinIO)를 불러 → PDF가 된다.
 * 그래서 앱을 실제 포트로 띄운다(MockMvc는 요청을 보낼 때만 쓴다). 크롬은 컨테이너 안에서 호스트의 이 포트로 들어온다.
 * 진짜 렌더링은 느려서 PDF 하나를 한 번만 만들고, 테스트마다 그 파일의 다른 면을 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PdfRenderTests {

	// 앱이 뜨기 전에 포트를 알아야 "크롬이 앱을 여는 주소"를 설정으로 넣을 수 있어서, 빈 포트를 미리 고른다.
	static final int APP_PORT = TestSocketUtils.findAvailableTcpPort();

	static final String APP_FROM_CHROME = "http://" + TestcontainersConfiguration.HOST_FROM_CONTAINER + ":" + APP_PORT;

	static final String COVER_TITLE = "3분기 성과";

	static final String SCRIPT_TEXT = "<script>alert(1)</script>";

	@DynamicPropertySource
	static void appAddress(DynamicPropertyRegistry registry) {
		registry.add("server.port", () -> APP_PORT);
		registry.add("app.pdf.app-base-url", () -> APP_FROM_CHROME);
	}

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	GotenbergClient gotenberg;

	DeckApi api;

	PdfApi pdf;

	// 앞표지, 사진 꽉(올린 사진 + 캡션), 한 문장, 구성원, 뒷표지
	static final int SLIDE_COUNT = 5;

	byte[] renderedPdf;

	@BeforeAll
	void renderOnce() throws Exception {
		// 컨테이너 안의 host.testcontainers.internal:{포트}가 호스트의 앱으로 이어진다.
		Testcontainers.exposeHostPorts(APP_PORT);
		api = new DeckApi(mockMvc, jdbcTemplate);
		pdf = new PdfApi(mockMvc);

		TestDeck deck = api.createDeck("분기 보고", COVER_TITLE);
		// 실제로 올리고 처리한 사진(원본 1600x900 → 480, 1080 WebP). 크롬이 MinIO에서 1080을 받는다.
		String image = new ImageApi(mockMvc).process(deck, TestImages.jpeg(1600, 900), "image/jpeg");
		long imageId = ((Number) JsonPath.read(image, "$.id")).longValue();
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}, \"caption\": \"%s\"}".formatted(imageId, SCRIPT_TEXT));
		api.addStatement(deck, "한 장에 하나의 강조");
		api.addSlide(deck, "TEAM", "{\"members\": [{\"name\": \"오기란\", \"role\": \"백엔드\"}]}");

		long jobId = pdf.requestJob(deck);
		String done = pdf.awaitDone(deck, jobId);
		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("READY");
		renderedPdf = download(JsonPath.read(done, "$.downloadUrl"));
	}

	@Test
	void READY가_된_PDF의_페이지_수는_슬라이드_수와_같고_첫_페이지에_앞표지_제목_글자가_들어_있다() throws Exception {
		try (PDDocument document = Loader.loadPDF(renderedPdf)) {
			assertThat(document.getNumberOfPages()).isEqualTo(SLIDE_COUNT);

			assertThat(textOfPage(document, 1)).contains(COVER_TITLE);
			// 마지막 쪽은 뒷표지다(쪽이 밀리거나 빈 쪽이 끼지 않았다).
			assertThat(textOfPage(document, SLIDE_COUNT)).isNotBlank().doesNotContain(COVER_TITLE);
		}
	}

	@Test
	void PDF_페이지_비율은_16대9다() throws Exception {
		try (PDDocument document = Loader.loadPDF(renderedPdf)) {
			for (PDPage page : document.getPages()) {
				PDRectangle box = page.getMediaBox();
				// 1280x720px = 960x540pt
				assertThat(box.getWidth()).isCloseTo(960f, within(0.5f));
				assertThat(box.getHeight()).isCloseTo(540f, within(0.5f));
			}
		}
	}

	@Test
	void PDF의_글꼴은_Pretendard이고_사진은_1080_크기로_들어가며_스크립트_문장은_글자로_보인다() throws Exception {
		try (PDDocument document = Loader.loadPDF(renderedPdf)) {
			List<String> fonts = new ArrayList<>();
			for (PDPage page : document.getPages()) {
				PDResources resources = page.getResources();
				for (COSName name : resources.getFontNames()) {
					// 크롬은 웹 글꼴을 Type 3 글꼴로 넣는다. 이름은 글꼴 설명(FontDescriptor)에 있다.
					fonts.add(resources.getFont(name).getFontDescriptor().getFontName());
				}
			}
			// 크롬 컨테이너에는 한글 글꼴이 없다. 우리 서버가 준 글꼴 파일로 그려졌다는 뜻이다.
			assertThat(fonts).isNotEmpty().allMatch(name -> name.contains("Pretendard"));

			// 사진 꽉은 두 번째 쪽이다.
			PDResources photoPage = document.getPage(1).getResources();
			List<Integer> imageWidths = new ArrayList<>();
			for (COSName name : photoPage.getXObjectNames()) {
				if (photoPage.getXObject(name) instanceof PDImageXObject image) {
					imageWidths.add(image.getWidth());
				}
			}
			assertThat(imageWidths).containsExactly(1080);
			assertThat(textOfPage(document, 2)).contains(SCRIPT_TEXT);
		}
	}

	@Test
	void 인쇄_화면이_이미지를_받지_못하면_빈_PDF가_READY로_저장되지_않고_작업이_FAILED가_된다() throws Exception {
		TestDeck deck = api.createDeck();
		// 행은 READY인데 저장소에 파일이 없는 이미지(크롬이 받으려 하면 저장소가 4xx를 준다).
		long missing = api.insertReadyImage(deck.id(), 1920, 1080);
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(missing));

		long jobId = pdf.requestJob(deck);
		String done = pdf.awaitDone(deck, jobId);

		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(done, "$.failureReason")).isEqualTo("RENDER_FAILED");
		assertThat(jdbcTemplate.queryForObject("SELECT file_key FROM pdf_export WHERE id = ?", String.class, jobId)).isNull();
	}

	@Test
	void 인쇄_화면이_데이터를_받지_못하면_크롬은_빈_화면의_PDF_대신_실패를_돌려준다() {
		// 틀린 렌더링 토큰으로 연 인쇄 화면: 인쇄용 조회가 401이다. Gotenberg는 409로 답한다(200과 빈 PDF가 아니다).
		assertThatThrownBy(() -> gotenberg.render(APP_FROM_CHROME + "/print#not-a-render-token"))
			.isInstanceOf(HttpClientErrorException.Conflict.class);
	}

	// Issue #56: 테마가 PDF까지 가는지는 진짜 크롬으로 그려야 안다(docs/acceptance.md 1절 "테마").
	// 색 값은 테마를 정한 곳(css/slide.css)에서 읽는다. 거기서 값을 바꿔도 이 테스트는 그대로다.
	@Test
	void 검은_바탕_덱의_PDF는_쪽의_바탕이_검은_바탕_테마의_바탕색이다() throws Exception {
		TestDeck deck = api.createDeck();
		api.addStatement(deck, "한 장에 하나의 강조");
		api.changeTheme(deck, "DARK");

		long jobId = pdf.requestJob(deck);
		String done = pdf.awaitDone(deck, jobId);

		assertThat(JsonPath.<String>read(done, "$.status")).isEqualTo("READY");
		String css = new String(new ClassPathResource("static/css/slide.css").getContentAsByteArray(), StandardCharsets.UTF_8);
		try (PDDocument dark = Loader.loadPDF(download(JsonPath.read(done, "$.downloadUrl")));
				PDDocument light = Loader.loadPDF(renderedPdf)) {
			// 한 문장 장: 검은 바탕 덱에서는 두 번째 쪽, @BeforeAll이 만든 흰 바탕 덱에서는 세 번째 쪽이다.
			BufferedImage darkPage = new PDFRenderer(dark).renderImageWithDPI(1, 36);
			BufferedImage lightPage = new PDFRenderer(light).renderImageWithDPI(2, 36);

			// 쪽의 네 구석과 가장자리 가운데가 모두 테마의 바탕색이다(쪽 끝까지 칠해졌다. 흰 틈이 없다).
			assertThat(edgeColors(darkPage)).allSatisfy(color -> assertCloseTo(color, themeColor(css, "DARK", "--slide-bg")));
			assertThat(edgeColors(lightPage)).allSatisfy(color -> assertCloseTo(color, themeColor(css, "LIGHT", "--slide-bg")));
			// 형광펜은 두 테마에서 같은 노랑이다. 쪽 가운데 줄 어딘가에 있다.
			assertThat(hasColor(darkPage, themeColor(css, "DARK", "--slide-mark"))).isTrue();
			assertThat(hasColor(lightPage, themeColor(css, "LIGHT", "--slide-mark"))).isTrue();
		}
	}

	// slide.css의 테마 정의에서 색 하나를 읽는다. 기본 테마(LIGHT)는 `.slide {` 블록이고, 다른 테마는 `.slide[data-theme="이름"] {` 블록이다.
	private static int themeColor(String css, String theme, String variable) {
		String selector = theme.equals("LIGHT") ? "\\.slide" : "\\.slide\\[data-theme=\"" + theme + "\"\\]";
		Matcher matcher = Pattern.compile(selector + "\\s*\\{[^}]*?" + variable + ":\\s*#([0-9a-f]{6})").matcher(css);
		assertThat(matcher.find()).as("slide.css에 %s 테마의 %s가 있다", theme, variable).isTrue();
		return Integer.parseInt(matcher.group(1), 16);
	}

	private static List<Integer> edgeColors(BufferedImage page) {
		int right = page.getWidth() - 1;
		int bottom = page.getHeight() - 1;
		int[][] points = { { 0, 0 }, { right, 0 }, { 0, bottom }, { right, bottom }, { right / 2, 0 }, { right / 2, bottom },
				{ 0, bottom / 2 }, { right, bottom / 2 } };
		List<Integer> colors = new ArrayList<>();
		for (int[] point : points) {
			colors.add(page.getRGB(point[0], point[1]) & 0xffffff);
		}
		return colors;
	}

	private static boolean hasColor(BufferedImage page, int expected) {
		for (int y = 0; y < page.getHeight(); y++) {
			for (int x = 0; x < page.getWidth(); x++) {
				if (distance(page.getRGB(x, y) & 0xffffff, expected) <= COLOR_TOLERANCE) {
					return true;
				}
			}
		}
		return false;
	}

	// PDF를 그림으로 바꾸면서 색이 한두 단계 달라질 수 있다.
	static final int COLOR_TOLERANCE = 3;

	private static void assertCloseTo(int actual, int expected) {
		assertThat(distance(actual, expected)).as("#%06x는 #%06x와 같은 색이다", actual, expected).isLessThanOrEqualTo(COLOR_TOLERANCE);
	}

	// 두 색의 빨강·초록·파랑 가운데 가장 크게 다른 값.
	private static int distance(int a, int b) {
		int max = 0;
		for (int shift = 0; shift <= 16; shift += 8) {
			max = Math.max(max, Math.abs(((a >> shift) & 0xff) - ((b >> shift) & 0xff)));
		}
		return max;
	}

	private static String textOfPage(PDDocument document, int pageNumber) throws Exception {
		PDFTextStripper stripper = new PDFTextStripper();
		stripper.setStartPage(pageNumber);
		stripper.setEndPage(pageNumber);
		return stripper.getText(document);
	}

	private static byte[] download(String url) throws Exception {
		HttpResponse<byte[]> response = HttpClient.newHttpClient()
			.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofByteArray());
		assertThat(response.statusCode()).isEqualTo(200);
		return response.body();
	}

}
