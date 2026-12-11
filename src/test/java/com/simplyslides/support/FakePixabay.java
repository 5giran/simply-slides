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
 * 같은 서버가 Pixabay 이미지 서버(/get/) 역할도 한다. 기본은 404이고, 테스트가 내려 줄 파일을 정한다.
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

		public static Reply image(byte[] bytes) {
			return new Reply(200, "image/jpeg", bytes, Map.of(), Duration.ZERO);
		}

		public static Reply redirect(String location) {
			return new Reply(302, "text/plain", new byte[0], Map.of("Location", location), Duration.ZERO);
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

	// 이미지 서버(/get/)가 받은 요청의 경로. 받은 순서대로.
	private final List<String> downloads = new CopyOnWriteArrayList<>();

	private volatile Function<String, Reply> imageServer = path -> Reply.error(404, "no image");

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
		server.createContext("/get/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			downloads.add(path);
			send(exchange, imageServer.apply(path));
		});
		server.setExecutor(threads);
		server.start();
	}

	/** 앱의 app.stock.api-url에 넣는 주소. */
	public String apiUrl() {
		return "http://localhost:" + server.getAddress().getPort() + "/api/";
	}

	/** 가짜 이미지 서버의 출처(scheme://host:port). 앱의 app.stock.download.allowed-origins에 넣는다. */
	public String origin() {
		return "http://localhost:" + server.getAddress().getPort();
	}

	/** 같은 서버를 다른 호스트 이름으로 가리키는 출처. 허용 목록에 없는 호스트로 쓴다. */
	public String otherHostOrigin() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	/** 테스트마다 처음 상태로: 받은 요청을 잊고 실제와 같은 동작으로 돌아간다. */
	public void reset() {
		apiCalls.clear();
		downloads.clear();
		api = this::real;
		imageServer = path -> Reply.error(404, "no image");
	}

	/** 이미지 서버가 어떤 경로든 이 파일을 준다. */
	public void serveImage(byte[] jpeg) {
		imageServer = path -> Reply.image(jpeg);
	}

	/** 이미지 서버의 응답을 경로에 따라 정한다(리다이렉트, 오류, 느린 응답 등). */
	public void imageServerReplies(Function<String, Reply> replies) {
		imageServer = replies;
	}

	public List<String> downloads() {
		return List.copyOf(downloads);
	}

	/** 사진 조회 요청(id가 있는 요청)만. */
	public List<Map<String, String>> photoCalls() {
		return apiCalls.stream().filter(params -> params.containsKey("id")).toList();
	}

	/**
	 * 사진 한 장의 조회 응답. 견본(photo.json)에서 사진 ID와 큰 사진의 주소만 바꾼다.
	 * 실제 응답의 주소는 https://pixabay.com/get/... 이다. 테스트에서는 그 자리에 이 가짜 서버가 있다.
	 */
	public String photoJson(long photoId, String largeImageUrl) {
		return fixture("photo.json").replace("\"id\": 113735", "\"id\": " + photoId)
			.replaceAll("\"largeImageURL\": \"[^\"]*\"", "\"largeImageURL\": \"" + largeImageUrl + "\"");
	}

	/** 이 사진을 내려받는 주소(가짜 이미지 서버). */
	public String imageUrl(long photoId) {
		return origin() + "/get/" + photoId + "_1280.jpg";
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
		if (params.containsKey("id")) {
			long photoId = Long.parseLong(params.get("id"));
			return Reply.json(photoJson(photoId, imageUrl(photoId)));
		}
		// 검색 결과의 큰 사진 주소도 가짜 이미지 서버를 가리키게 한다(미리보기 주소는 견본 그대로다).
		return Reply.json(fixture("search.json").replace("\"largeImageURL\": \"https://pixabay.com/get/",
				"\"largeImageURL\": \"" + origin() + "/get/"));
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
