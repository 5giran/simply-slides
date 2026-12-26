package com.simplyslides.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.auth.Tokens;

/**
 * 통합 테스트가 함께 쓰는 준비 코드. 덱은 실제 API로 만들고,
 * API로 만들기 번거로운 상태(처리가 끝난 이미지, 끊긴 PDF 작업)는 행을 직접 넣는다.
 */
public class DeckApi {

	public record TestDeck(long id, String editToken, String shareToken) {

		public String bearer() {
			return "Bearer " + editToken;
		}

	}

	private final MockMvc mockMvc;

	private final JdbcTemplate jdbcTemplate;

	public DeckApi(MockMvc mockMvc, JdbcTemplate jdbcTemplate) {
		this.mockMvc = mockMvc;
		this.jdbcTemplate = jdbcTemplate;
	}

	public TestDeck createDeck() throws Exception {
		return createDeck("분기 보고", "3분기 성과");
	}

	public TestDeck createDeck(String title, String coverTitle) throws Exception {
		MvcResult result = mockMvc
			.perform(post("/api/decks").contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\": \"%s\", \"coverTitle\": \"%s\"}".formatted(title, coverTitle)))
			.andExpect(status().isCreated())
			.andReturn();
		String body = result.getResponse().getContentAsString();
		String editToken = JsonPath.read(body, "$.editToken");
		String shareToken = JsonPath.read(body, "$.shareToken");
		Long id = jdbcTemplate.queryForObject("SELECT id FROM deck WHERE edit_token_hash = ?", Long.class,
				Tokens.sha256Hex(editToken));
		return new TestDeck(id, editToken, shareToken);
	}

	/** 지금 덱 버전의 ETag 값(따옴표 포함). 수정 요청의 If-Match에 그대로 넣는다. */
	public String etag(TestDeck deck) throws Exception {
		return mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
	}

	/** 슬라이드를 뒷표지 앞에 하나 더한다. 지금 덱 버전을 읽어 If-Match로 보낸다. 슬라이드 ID를 돌려준다. */
	public long addSlide(TestDeck deck, String layout, String contentJson) throws Exception {
		String body = mockMvc
			.perform(post("/api/deck/slides").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, "\"" + version(deck) + "\"")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"layout\": \"%s\", \"content\": %s}".formatted(layout, contentJson)))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return ((Number) JsonPath.read(body, "$.id")).longValue();
	}

	/** "한 문장" 슬라이드를 하나 더한다. */
	public long addStatement(TestDeck deck, String text) throws Exception {
		return addSlide(deck, "STATEMENT", "{\"text\": \"%s\"}".formatted(text));
	}

	/** 덱의 테마를 바꾼다(PATCH /api/deck). 지금 덱 버전을 읽어 If-Match로 보낸다. */
	public void changeTheme(TestDeck deck, String theme) throws Exception {
		mockMvc
			.perform(patch("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, ifMatch(deck))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"theme\": \"%s\"}".formatted(theme)))
			.andExpect(status().isOk());
	}

	/** 덱의 슬라이드 ID를 순서(position)대로. */
	public List<Long> slideIdsInOrder(TestDeck deck) {
		return jdbcTemplate.queryForList("SELECT id FROM slide WHERE deck_id = ? ORDER BY position, id", Long.class,
				deck.id());
	}

	/** 덱의 순서 값을 작은 것부터. 빈틈과 중복이 없으면 0, 1, 2, ... 이다. */
	public List<Integer> positions(TestDeck deck) {
		return jdbcTemplate.queryForList("SELECT position FROM slide WHERE deck_id = ? ORDER BY position",
				Integer.class, deck.id());
	}

	public String ifMatch(TestDeck deck) {
		return "\"" + version(deck) + "\"";
	}

	public long version(TestDeck deck) {
		return jdbcTemplate.queryForObject("SELECT version FROM deck WHERE id = ?", Long.class, deck.id());
	}

	/** 처리가 끝난(READY) 이미지를 덱에 넣는다. 파일 행도 새로 만든다. 덱 이미지 ID를 돌려준다. */
	public long insertReadyImage(long deckId, int width, int height) {
		long fileId = insertImageFile(width, height);
		return insertDeckImage(deckId, fileId, "READY");
	}

	public long insertImageFile(int width, int height) {
		String hash = Tokens.sha256Hex(UUID.randomUUID().toString());
		jdbcTemplate.update("""
				INSERT INTO image_file (content_hash, original_key, width, height, dominant_color, processed, created_at)
				VALUES (?, ?, ?, ?, '#336699', TRUE, UTC_TIMESTAMP(6))
				""", hash, "originals/" + hash, width, height);
		return jdbcTemplate.queryForObject("SELECT id FROM image_file WHERE content_hash = ?", Long.class, hash);
	}

	public long insertDeckImage(long deckId, Long imageFileId, String status) {
		jdbcTemplate.update("""
				INSERT INTO deck_image (deck_id, image_file_id, source, status, status_changed_at, created_at)
				VALUES (?, ?, 'UPLOAD', ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
				""", deckId, imageFileId, status);
		return jdbcTemplate.queryForObject("SELECT MAX(id) FROM deck_image WHERE deck_id = ?", Long.class, deckId);
	}

	/**
	 * 성능 측정 계획 4번의 덱: 슬라이드 slideCount장(표지 포함). 구성원 페이지 1장(6명, 사진 포함),
	 * 나머지의 절반은 사진 꽉(슬라이드마다 다른 사진), 절반은 한 문장.
	 */
	public TestDeck createDeckWithImages(int slideCount) throws Exception {
		TestDeck deck = createDeck();
		StringBuilder members = new StringBuilder();
		for (int i = 1; i <= 6; i++) {
			members.append(i == 1 ? "" : ", ")
				.append("{\"name\": \"구성원 %d\", \"image\": {\"imageId\": %d}}".formatted(i,
						insertReadyImage(deck.id(), 800, 800)));
		}
		addSlide(deck, "TEAM", "{\"members\": [" + members + "]}");
		for (int i = 0; i < slideCount - 3; i++) {
			if (i % 2 == 0) {
				addSlide(deck, "FULL_PHOTO",
						"{\"image\": {\"imageId\": %d}}".formatted(insertReadyImage(deck.id(), 1920, 1080)));
			}
			else {
				addStatement(deck, "문장 " + i);
			}
		}
		return deck;
	}

	public void insertPdfExport(long deckId, long deckVersion) {
		insertPdfExport(deckId, deckVersion, "QUEUED");
	}

	/** PDF 작업 행을 직접 넣는다(서버가 재시작으로 끊긴 작업을 만들 때 쓴다). 작업 ID를 돌려준다. */
	public long insertPdfExport(long deckId, long deckVersion, String status) {
		jdbcTemplate.update("""
				INSERT INTO pdf_export (deck_id, deck_version, status, created_at, updated_at)
				VALUES (?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
				""", deckId, deckVersion, status);
		return jdbcTemplate.queryForObject("SELECT id FROM pdf_export WHERE deck_id = ? AND deck_version = ?",
				Long.class, deckId, deckVersion);
	}

	public int count(String table, long deckId) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE deck_id = ?", Integer.class,
				deckId);
	}

	/** 덱의 마지막 사용 시각을 hours시간 전으로 돌린다. 실제로 기다리지 않고 "오래 쓰이지 않은 덱"을 만든다. */
	public void lastUsedHoursAgo(TestDeck deck, long hours) {
		jdbcTemplate.update("UPDATE deck SET last_used_at = UTC_TIMESTAMP(6) - INTERVAL ? HOUR WHERE id = ?", hours,
				deck.id());
	}

	/** 기록된 마지막 사용 시각이 지금부터 몇 초 전인가. */
	public long secondsSinceLastUse(TestDeck deck) {
		return jdbcTemplate.queryForObject(
				"SELECT TIMESTAMPDIFF(SECOND, last_used_at, UTC_TIMESTAMP(6)) FROM deck WHERE id = ?", Long.class,
				deck.id());
	}

	public boolean deckExists(TestDeck deck) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM deck WHERE id = ?", Integer.class, deck.id()) == 1;
	}

}
