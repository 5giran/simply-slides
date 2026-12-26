package com.simplyslides.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.support.DeckApi.TestDeck;

import tools.jackson.databind.json.JsonMapper;

/** URL로 가져오기 테스트가 함께 쓰는 준비 코드. */
public class UrlImportApi {

	/** 가짜 웹 서버가 쓰는 공개 IP와 이름. 실제로 이 주소에 접속하지 않는다(FakeInternet이 연결을 가짜 웹 서버에 꽂는다). */
	public static final String PUBLIC_IP = "93.184.216.34";

	public static final String HOST = "images.example.com";

	private static final JsonMapper json = JsonMapper.builder().build();

	private final MockMvc mockMvc;

	public UrlImportApi(MockMvc mockMvc) {
		this.mockMvc = mockMvc;
	}

	/** 가짜 인터넷과 가짜 웹 서버를 비우고, images.example.com이 가짜 웹 서버로 가게 한다. */
	public static void connect(FakeInternet internet, FakeWeb web) {
		internet.reset();
		web.reset();
		internet.name(HOST, PUBLIC_IP);
		internet.serve(PUBLIC_IP, web.port());
	}

	/** POST /api/deck/images/url */
	public ResultActions importUrl(TestDeck deck, String url) throws Exception {
		return mockMvc.perform(post("/api/deck/images/url").header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(java.util.Map.of("url", url))));
	}

	/** 가져오기 응답(202)에서 덱 이미지 ID를 읽는다. */
	public static long imageId(ResultActions accepted) throws Exception {
		return ((Number) JsonPath.read(accepted.andReturn().getResponse().getContentAsString(), "$.id")).longValue();
	}

}
