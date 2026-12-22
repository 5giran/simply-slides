package com.simplyslides.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 가짜 LLM. 이 컴퓨터의 빈 포트에서 뜨는 작은 HTTP 서버다(JDK에 들어 있는 HttpServer). FakePixabay와 같은 모양이다.
 * OpenAI의 Chat Completions 주소(POST /v1/chat/completions) 하나만 흉내 낸다.
 * 받은 요청을 모두 기억해서, 테스트가 "LLM을 몇 번 불렀나"와 "무엇을 보냈나"를 확인한다.
 * 돌려줄 답(덱 초안 JSON, 오류, 늦은 답)은 테스트가 정한다. 따로 정하지 않으면 규칙에 맞는 초안 하나를 준다.
 */
public class FakeLlm implements AutoCloseable {

	/** 테스트의 앱이 쓰는 API 키. 응답과 로그에 이 글자가 없는지 본다. */
	public static final String API_KEY = "fake-openai-key-4b1d8e6a";

	/** 규칙에 맞는 초안: 한 문장, 큰 숫자, 목차 한 장씩. */
	public static final String VALID_DRAFT = """
			{"title": "3분기 성과",
			 "slides": [
			  {"layout": "AGENDA", "content": {"text": null, "number": null, "description": null, "items": ["매출", "고객", "다음 분기"]}},
			  {"layout": "BIG_NUMBER", "content": {"text": null, "number": "42%", "description": "작년 같은 분기보다 늘어난 매출", "items": null}},
			  {"layout": "STATEMENT", "content": {"text": "다음 분기에는 재구매에 집중한다", "number": null, "description": null, "items": null}}
			 ]}
			""";

	/** 받은 요청 하나: Authorization 헤더와 본문(JSON 글자 그대로). */
	public record Call(String authorization, String body) {
	}

	/**
	 * 돌려줄 답. status가 200이면 content를 모델의 출력으로 감싼 Chat Completions 응답을 주고, 아니면 OpenAI 모양의 오류를 준다.
	 */
	public record Reply(int status, String content, Duration delay) {

		/** 모델이 이 글자를 출력했다. */
		public static Reply content(String content) {
			return new Reply(200, content, Duration.ZERO);
		}

		public static Reply error(int status) {
			return new Reply(status, "", Duration.ZERO);
		}

		public Reply after(Duration delay) {
			return new Reply(status, content, delay);
		}

	}

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HttpServer server;

	private final ExecutorService threads = Executors.newCachedThreadPool();

	private final List<Call> calls = new CopyOnWriteArrayList<>();

	// 지금 답을 기다리는 요청 수와, 그 수가 가장 컸던 때의 값. 동시 실행 상한이 지켜졌는지 본다.
	// reset 때 새 카운터로 바꾼다. 앞 테스트에서 아직 답을 보내는 중인 요청(앱이 시간 초과로 먼저 끊은 것)이 다음 테스트의 수에 섞이지 않는다.
	private volatile AtomicInteger inFlight = new AtomicInteger();

	private final AtomicInteger maxInFlight = new AtomicInteger();

	private volatile Function<Call, Reply> replies = call -> Reply.content(VALID_DRAFT);

	public FakeLlm() {
		try {
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		server.createContext("/v1/chat/completions", exchange -> {
			Call call = new Call(exchange.getRequestHeaders().getFirst("Authorization"),
					new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			calls.add(call);
			AtomicInteger counter = inFlight;
			maxInFlight.accumulateAndGet(counter.incrementAndGet(), Math::max);
			try {
				send(exchange, replies.apply(call));
			}
			finally {
				counter.decrementAndGet();
			}
		});
		server.setExecutor(threads);
		server.start();
	}

	/** 앱의 spring.ai.openai.base-url에 넣는 주소. */
	public String baseUrl() {
		return "http://localhost:" + server.getAddress().getPort() + "/v1";
	}

	/** 테스트마다 처음 상태로: 받은 요청을 잊고 규칙에 맞는 초안을 주는 동작으로 돌아간다. */
	public void reset() {
		calls.clear();
		inFlight = new AtomicInteger();
		maxInFlight.set(0);
		replies = call -> Reply.content(VALID_DRAFT);
	}

	public void replies(Reply reply) {
		replies = call -> reply;
	}

	/** 받은 순서대로 하나씩 답한다. 마지막 답은 그 뒤의 요청에도 계속 쓴다. */
	public void repliesInOrder(Reply... inOrder) {
		AtomicInteger next = new AtomicInteger();
		replies = call -> inOrder[Math.min(next.getAndIncrement(), inOrder.length - 1)];
	}

	public void replies(Function<Call, Reply> replies) {
		this.replies = replies;
	}

	public List<Call> calls() {
		return List.copyOf(calls);
	}

	/** 지금 답을 기다리는 요청 수. */
	public int inFlight() {
		return inFlight.get();
	}

	/** 동시에 답을 기다린 요청 수의 최댓값. */
	public int maxInFlight() {
		return maxInFlight.get();
	}

	private static void send(HttpExchange exchange, Reply reply) throws IOException {
		try (exchange) {
			if (!reply.delay().isZero()) {
				Thread.sleep(reply.delay());
			}
			byte[] body = (reply.status() == 200 ? completion(reply.content()) : error())
				.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(reply.status(), body.length);
			exchange.getResponseBody().write(body);
		}
		catch (InterruptedException stopped) {
			Thread.currentThread().interrupt();
		}
		catch (IOException clientGone) {
			// 앱이 시간 초과로 먼저 끊은 경우다.
		}
	}

	// OpenAI Chat Completions 응답의 모양(공식 문서, 2026-12-22). 모델의 출력은 choices[0].message.content에 글자로 들어 있다.
	private static String completion(String content) {
		ObjectNode message = JSON.createObjectNode().put("role", "assistant").put("content", content);
		message.putNull("refusal");
		ObjectNode choice = JSON.createObjectNode().put("index", 0).put("finish_reason", "stop");
		choice.set("message", message);
		ObjectNode root = JSON.createObjectNode()
			.put("id", "chatcmpl-fake")
			.put("object", "chat.completion")
			.put("created", 1_797_000_000)
			.put("model", "fake-model");
		root.putArray("choices").add(choice);
		root.set("usage",
				JSON.createObjectNode().put("prompt_tokens", 1200).put("completion_tokens", 300).put("total_tokens", 1500));
		return root.toString();
	}

	private static String error() {
		return """
				{"error": {"message": "fake error", "type": "server_error", "param": null, "code": null}}
				""";
	}

	@Override
	public void close() {
		server.stop(0);
		threads.shutdownNow();
	}

}
