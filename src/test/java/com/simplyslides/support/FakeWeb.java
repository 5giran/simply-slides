package com.simplyslides.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * 가짜 웹 서버. 사용자가 준 주소의 서버 역할을 한다. 이 컴퓨터의 빈 포트에서 뜬다(JDK에 들어 있는 HttpServer).
 * 테스트가 요청마다 무엇을 돌려줄지 정한다(이미지, 리다이렉트, 느린 응답, 큰 응답, 이미지인 척하는 HTML).
 * 루프백에 떠 있으므로 운영 코드의 주소 검사로는 닿을 수 없다. 테스트는 FakeInternet으로 "공개 IP로 가는 연결"을 여기에 꽂는다.
 */
public class FakeWeb implements AutoCloseable {

	/** 받은 요청. host는 Host 머리글, target은 경로와 쿼리다. */
	public record Request(String host, String target) {
	}

	public record Reply(int status, String contentType, byte[] body, Map<String, String> headers, Duration delay,
			boolean endless) {

		public static Reply image(byte[] bytes) {
			return of("image/jpeg", bytes);
		}

		public static Reply of(String contentType, byte[] bytes) {
			return new Reply(200, contentType, bytes, Map.of(), Duration.ZERO, false);
		}

		public static Reply status(int status) {
			return new Reply(status, "text/plain", "error".getBytes(StandardCharsets.UTF_8), Map.of(), Duration.ZERO, false);
		}

		public static Reply redirect(String location) {
			return new Reply(302, "text/plain", new byte[0], Map.of("Location", location), Duration.ZERO, false);
		}

		/** 길이를 말하지 않고, 받는 쪽이 끊을 때까지 계속 보낸다. 얼마나 보냈는지는 FakeWeb.bytesSent로 안다. */
		public static Reply neverEnding() {
			return new Reply(200, "image/jpeg", new byte[0], Map.of(), Duration.ZERO, true);
		}

		/** 응답을 보내기 전에 이만큼 기다린다. */
		public Reply after(Duration delay) {
			return new Reply(status, contentType, body, headers, delay, endless);
		}

		public Reply withHeader(String name, String value) {
			Map<String, String> added = new LinkedHashMap<>(headers);
			added.put(name, value);
			return new Reply(status, contentType, body, added, delay, endless);
		}

	}

	private final HttpServer server;

	private final ExecutorService threads = Executors.newCachedThreadPool();

	private final List<Request> requests = new CopyOnWriteArrayList<>();

	private volatile Function<Request, Reply> replies = request -> Reply.status(404);

	private final AtomicLong bytesSent = new AtomicLong();

	public FakeWeb() {
		try {
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		server.createContext("/", exchange -> {
			Request request = new Request(exchange.getRequestHeaders().getFirst("Host"),
					exchange.getRequestURI().toString());
			requests.add(request);
			send(exchange, replies.apply(request));
		});
		server.setExecutor(threads);
		server.start();
	}

	/** 이 서버가 듣는 포트(이 컴퓨터). FakeInternet.serve에 넣는다. */
	public int port() {
		return server.getAddress().getPort();
	}

	/** 어떤 요청이든 이 파일을 준다. */
	public void serve(byte[] image) {
		replies = request -> Reply.image(image);
	}

	public void replies(Function<Request, Reply> replies) {
		this.replies = replies;
	}

	/** 받은 요청들. 받은 순서대로. */
	public List<Request> requests() {
		return List.copyOf(requests);
	}

	/** 끝없이 보내는 응답(Reply.neverEnding)으로 보낸 바이트 수. 받는 쪽이 끊을 때까지 센다. */
	public long bytesSent() {
		return bytesSent.get();
	}

	public void reset() {
		requests.clear();
		bytesSent.set(0);
		replies = request -> Reply.status(404);
	}

	private void send(HttpExchange exchange, Reply reply) {
		try (exchange) {
			if (!reply.delay().isZero()) {
				Thread.sleep(reply.delay());
			}
			exchange.getResponseHeaders().add("Content-Type", reply.contentType());
			reply.headers().forEach(exchange.getResponseHeaders()::add);
			if (reply.endless()) {
				// 길이 0은 "길이를 모른다"는 뜻이다. 조각으로 나눠(chunked) 보낸다.
				exchange.sendResponseHeaders(reply.status(), 0);
				byte[] block = new byte[64 * 1024];
				while (true) {
					exchange.getResponseBody().write(block);
					bytesSent.addAndGet(block.length);
				}
			}
			exchange.sendResponseHeaders(reply.status(), reply.body().length == 0 ? -1 : reply.body().length);
			exchange.getResponseBody().write(reply.body());
		}
		catch (InterruptedException stopped) {
			Thread.currentThread().interrupt();
		}
		catch (IOException clientGone) {
			// 앱이 시간이나 크기 상한에 걸려 먼저 끊은 경우다.
		}
	}

	@Override
	public void close() {
		server.stop(0);
		threads.shutdownNow();
	}

}
