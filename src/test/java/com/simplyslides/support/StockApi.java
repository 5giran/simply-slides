package com.simplyslides.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.concurrent.atomic.AtomicLong;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.support.DeckApi.TestDeck;

/** 소재 가져오기 테스트가 함께 쓰는 준비 코드. */
public class StockApi {

	// 테스트마다 다른 사진 ID를 쓴다(사진 조회 캐시가 섞이지 않는다). 실제 Pixabay의 ID와 겹치지 않게 큰 수에서 시작한다.
	private static final AtomicLong nextPhotoId = new AtomicLong(System.currentTimeMillis());

	private final MockMvc mockMvc;

	public StockApi(MockMvc mockMvc) {
		this.mockMvc = mockMvc;
	}

	public static long newPhotoId() {
		return nextPhotoId.incrementAndGet();
	}

	/** POST /api/deck/images/pixabay */
	public ResultActions importPhoto(TestDeck deck, long photoId) throws Exception {
		return mockMvc.perform(post("/api/deck/images/pixabay").header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"photoId\": %d}".formatted(photoId)));
	}

	/** 가져오기 응답(202)에서 덱 이미지 ID를 읽는다. */
	public static long imageId(ResultActions accepted) throws Exception {
		return ((Number) JsonPath.read(accepted.andReturn().getResponse().getContentAsString(), "$.id")).longValue();
	}

}
