package com.simplyslides.support;

import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * 이미지 테스트가 함께 쓰는 준비 코드. 화면이 하는 순서 그대로 실제 API와 실제 MinIO를 거친다:
 * 업로드 URL 발급 → 받은 주소로 PUT → 완료 알림 → 상태 조회.
 */
public class ImageApi {

	public record Upload(long id, String uploadUrl) {
	}

	private final MockMvc mockMvc;

	private final HttpClient http = HttpClient.newHttpClient();

	public ImageApi(MockMvc mockMvc) {
		this.mockMvc = mockMvc;
	}

	public Upload requestUpload(TestDeck deck, String contentType, long size) throws Exception {
		String body = mockMvc
			.perform(post("/api/deck/images/uploads").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"contentType\": \"%s\", \"size\": %d}".formatted(contentType, size)))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return new Upload(((Number) JsonPath.read(body, "$.id")).longValue(), JsonPath.read(body, "$.uploadUrl"));
	}

	/** presigned URL로 저장소에 바로 올린다(브라우저가 하는 일). HTTP 상태를 돌려준다. */
	public int put(String uploadUrl, String contentType, byte[] bytes) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(uploadUrl))
			.header(HttpHeaders.CONTENT_TYPE, contentType)
			.PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
			.build();
		return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	/** 업로드 URL을 받아 파일을 올린다. 완료 알림은 보내지 않는다. 덱 이미지 ID를 돌려준다. */
	public long upload(TestDeck deck, byte[] bytes, String contentType) throws Exception {
		Upload upload = requestUpload(deck, contentType, bytes.length);
		int status = put(upload.uploadUrl(), contentType, bytes);
		if (status != 200) {
			throw new IllegalStateException("업로드 실패: HTTP " + status);
		}
		return upload.id();
	}

	public void complete(TestDeck deck, long imageId) throws Exception {
		mockMvc.perform(post("/api/deck/images/" + imageId + "/complete").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isAccepted());
	}

	/** 올리고, 완료 알림을 보내고, 처리가 끝날 때까지 기다린다. 끝난 이미지의 응답 JSON을 돌려준다. */
	public String process(TestDeck deck, byte[] bytes, String contentType) throws Exception {
		long imageId = upload(deck, bytes, contentType);
		complete(deck, imageId);
		return awaitDone(deck, imageId);
	}

	/** 화면처럼 상태를 주기적으로 조회해서 READY나 FAILED가 될 때까지 기다린다. 마지막 응답 JSON을 돌려준다. */
	public String awaitDone(TestDeck deck, long imageId) {
		AtomicReference<String> last = new AtomicReference<>();
		await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(100)).until(() -> {
			last.set(image(deck, imageId));
			String status = JsonPath.read(last.get(), "$.status");
			return status.equals("READY") || status.equals("FAILED");
		});
		return last.get();
	}

	public String image(TestDeck deck, long imageId) throws Exception {
		return mockMvc.perform(get("/api/deck/images/" + imageId).header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	/** 이 덱에서 쓴 이미지 목록(JSON). */
	public String list(TestDeck deck) throws Exception {
		return mockMvc.perform(get("/api/deck/images").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

}
