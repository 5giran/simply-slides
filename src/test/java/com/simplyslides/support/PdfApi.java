package com.simplyslides.support;

import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * PDF 테스트가 함께 쓰는 준비 코드. 화면이 하는 순서 그대로 실제 API를 거친다: PDF 요청 → 상태 조회.
 */
public class PdfApi {

	private final MockMvc mockMvc;

	public PdfApi(MockMvc mockMvc) {
		this.mockMvc = mockMvc;
	}

	public ResultActions request(TestDeck deck) throws Exception {
		return mockMvc.perform(post("/api/deck/pdf").header(HttpHeaders.AUTHORIZATION, deck.bearer()));
	}

	/** PDF를 요청하고(202) 작업 ID를 돌려준다. */
	public long requestJob(TestDeck deck) throws Exception {
		String body = request(deck).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
		return ((Number) JsonPath.read(body, "$.id")).longValue();
	}

	/** 작업 하나의 응답 JSON. */
	public String job(TestDeck deck, long jobId) throws Exception {
		return mockMvc.perform(get("/api/deck/pdf/" + jobId).header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	public String statusOf(TestDeck deck, long jobId) throws Exception {
		return JsonPath.read(job(deck, jobId), "$.status");
	}

	/** 작업이 이 상태가 될 때까지 기다린다. */
	public void awaitStatus(TestDeck deck, long jobId, String status) {
		await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(50)).until(() -> statusOf(deck, jobId).equals(status));
	}

	/** 화면처럼 상태를 주기적으로 조회해서 READY나 FAILED가 될 때까지 기다린다. 마지막 응답 JSON을 돌려준다. */
	public String awaitDone(TestDeck deck, long jobId) {
		AtomicReference<String> last = new AtomicReference<>();
		await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofMillis(100)).until(() -> {
			last.set(job(deck, jobId));
			String status = JsonPath.read(last.get(), "$.status");
			return status.equals("READY") || status.equals("FAILED");
		});
		return last.get();
	}

}
