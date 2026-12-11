package com.simplyslides.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * 가짜 Pixabay. 이 컴퓨터의 빈 포트에서 뜨는 작은 HTTP 서버다(JDK에 들어 있는 HttpServer).
 * 돌려주는 본문은 실제 Pixabay에서 받아 둔 응답이다(src/test/resources/pixabay, 2026-12-11).
 * 받은 요청을 모두 기억해서, 테스트가 "Pixabay를 몇 번 불렀나"와 "무엇을 보냈나"를 확인한다.
 * 기본 동작은 실제와 같다: 키가 틀리면 400과 글자 한 줄, id가 있으면 사진 한 장, 없으면 검색 결과.
 */
public class FakePixabay implements AutoCloseable {

	/** 테스트의 앱이 쓰는 API 키. 응답과 로그에 이 글자가 없는지 본다. */
	public static final String API_KEY = "fake-pixabay-key-7f3a9c2e";

	public record Reply(int status, String contentType, byte[] body, Map<String, String> headers, Duration delay) {

		public static Reply json(String body) {
			return new Reply(200, "application/json", body.getBytes(StandardCharsets.UTF_8), Map.of(), Duration.ZERO);
		}

		/** Pixabay의 오류 응답: 상태 코드와 글자 한 줄. */
		public static Reply error(int status, String text) {
			return new Reply(status, "text/html; charset=utf-8", text.getBytes(StandardCharsets.UTF_8), Map.of(),
					Duration.ZERO);
		}

		public Reply withHeader(String name, String value) {
			Map<String, String> added = new LinkedHashMap<>(headers);
			added.put(name, value);
			return new Reply(status, contentType, body, added, delay);
		}

		public Reply after(Duration delay) {
			return new Reply(status, contentType, body, headers, delay);
		}

	}

	private final HttpServer server;

	private final ExecutorService threads = Executors.newCachedThreadPool();

	// API(/api/)가 받은 요청의 쿼리 파라미터. 받은 순서대로.
	private final List<Map<String, String>> apiCalls = new CopyOnWriteArrayList<>();

	private volatile Function<Map<String, String>, Reply> api = this::real;

	public FakePixabay() {
		try {
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		server.createContext("/api/", exchange -> {
			Map<String, String> params = params(exchange.getRequestURI().getRawQuery());
			apiCalls.add(params);
			send(exchange, api.apply(params));
		});
		server.setExecutor(threads);
		server.start();
	}

	/** 앱의 app.stock.api-url에 넣는 주소. */
	public String apiUrl() {
		return "http://localhost:" + server.getAddress().getPort() + "/api/";
	}

	/** 테스트마다 처음 상태로: 받은 요청을 잊고 실제와 같은 동작으로 돌아간다. */
	public void reset() {
		apiCalls.clear();
		api = this::real;
	}

	/** API가 이 응답만 돌려주게 한다(오류, 느린 응답 등). */
	public void apiReplies(Reply reply) {
		api = params -> reply;
	}

	public void apiReplies(Function<Map<String, String>, Reply> replies) {
		api = replies;
	}

	public List<Map<String, String>> apiCalls() {
		return List.copyOf(apiCalls);
	}

	/** 검색 요청(id 없이 온 요청)만. */
	public List<Map<String, String>> searchCalls() {
		return apiCalls.stream().filter(params -> !params.containsKey("id")).toList();
	}

	/** 실제 Pixabay처럼 답한다. */
	public Reply real(Map<String, String> params) {
		if (!API_KEY.equals(params.get("key"))) {
			return Reply.error(400, fixture("invalid-key.txt"));
		}
		return Reply.json(fixture("search.json"));
	}

	/** 실제 Pixabay에서 받아 둔 응답. */
	public static String fixture(String name) {
		try (InputStream in = FakePixabay.class.getResourceAsStream("/pixabay/" + name)) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void send(HttpExchange exchange, Reply reply) throws IOException {
		try (exchange) {
			if (!reply.delay().isZero()) {
				Thread.sleep(reply.delay());
			}
			exchange.getResponseHeaders().add("Content-Type", reply.contentType());
			reply.headers().forEach(exchange.getResponseHeaders()::add);
			exchange.sendResponseHeaders(reply.status(), reply.body().length == 0 ? -1 : reply.body().length);
			exchange.getResponseBody().write(reply.body());
		}
		catch (InterruptedException stopped) {
			Thread.currentThread().interrupt();
		}
		catch (IOException clientGone) {
			// 앱이 시간 초과로 먼저 끊은 경우다.
		}
	}

	private static Map<String, String> params(String rawQuery) {
		Map<String, String> params = new LinkedHashMap<>();
		if (rawQuery != null) {
			for (String pair : rawQuery.split("&")) {
				int equals = pair.indexOf('=');
				String name = equals < 0 ? pair : pair.substring(0, equals);
				String value = equals < 0 ? "" : pair.substring(equals + 1);
				params.put(URLDecoder.decode(name, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
			}
		}
		return params;
	}

	@Override
	public void close() {
		server.stop(0);
		threads.shutdownNow();
	}

}
