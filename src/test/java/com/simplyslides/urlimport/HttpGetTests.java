package com.simplyslides.urlimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Issue #17 완료 조건: 내려받기의 상한 (docs/acceptance.md 5절 "내려받기").
 * 소켓으로 응답을 직접 읽는 코드라서, 상대 서버가 보낼 수 있는 모양을 글자 그대로 만들어 본다.
 * 서버는 이 컴퓨터의 빈 포트에서 연결 하나만 받고, 요청을 읽은 뒤 테스트가 적은 바이트를 그대로 보낸다.
 */
class HttpGetTests {

	static final URI ADDRESS = URI.create("http://images.example.com/photos/cat.jpg?size=large&sig=a%2Fb");

	static final int MAX_BYTES = 1000;

	interface Script {

		void write(OutputStream out) throws Exception;

	}

	/** 연결 하나를 받아 적어 둔 대로 답하는 서버. */
	static final class ScriptedServer implements AutoCloseable {

		private final ServerSocket listener;

		volatile String request = "";

		ScriptedServer(Script script) throws IOException {
			listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
			Thread.ofPlatform().daemon().start(() -> {
				try (Socket client = listener.accept()) {
					request = readHead(client.getInputStream());
					script.write(client.getOutputStream());
					client.getOutputStream().flush();
				}
				catch (Exception clientGone) {
					// 테스트하는 쪽이 상한에 걸려 먼저 끊은 경우다.
				}
			});
		}

		Socket connect() throws IOException {
			return new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
		}

		// 빈 줄(머리글의 끝)까지 읽는다.
		private static String readHead(InputStream in) throws IOException {
			ByteArrayOutputStream head = new ByteArrayOutputStream();
			while (!head.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
				int next = in.read();
				if (next < 0) {
					break;
				}
				head.write(next);
			}
			return head.toString(StandardCharsets.US_ASCII);
		}

		@Override
		public void close() throws IOException {
			listener.close();
		}

	}

	ScriptedServer server;

	@AfterEach
	void tearDown() throws IOException {
		if (server != null) {
			server.close();
		}
	}

	@Test
	void 요청은_경로와_쿼리를_그대로_보내고_Host는_주소의_이름이며_연결을_다시_쓰지_않는다() throws Exception {
		HttpGet.Response response = get(out -> out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nabc")));

		assertThat(response.status()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(ascii("abc"));
		assertThat(server.request).startsWith("GET /photos/cat.jpg?size=large&sig=a%2Fb HTTP/1.1\r\n")
			.contains("\r\nHost: images.example.com\r\n")
			.contains("\r\nConnection: close\r\n")
			.contains("\r\nAccept-Encoding: identity\r\n");
	}

	@Test
	void Content_Length만큼만_읽는다_뒤에_더_와도_읽지_않는다() throws Exception {
		HttpGet.Response response = get(
				out -> out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello-and-more-bytes")));

		assertThat(response.body()).isEqualTo(ascii("hello"));
	}

	@Test
	void 조각으로_나눠_보내는_응답을_이어_붙인다() throws Exception {
		HttpGet.Response response = get(out -> out.write(ascii(
				"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6;name=value\r\n world\r\n0\r\n\r\n")));

		assertThat(response.body()).isEqualTo(ascii("hello world"));
	}

	@Test
	void 길이를_말하지_않는_응답은_연결이_끝날_때까지_읽는다() throws Exception {
		HttpGet.Response response = get(out -> out.write(ascii("HTTP/1.1 200 OK\r\n\r\nuntil the end")));

		assertThat(response.body()).isEqualTo(ascii("until the end"));
	}

	@Test
	void 임시_응답_1xx는_건너뛰고_진짜_응답을_읽는다() throws Exception {
		HttpGet.Response response = get(out -> out.write(ascii(
				"HTTP/1.1 103 Early Hints\r\nLink: </a.css>\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")));

		assertThat(response.status()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(ascii("ok"));
	}

	@Test
	void 리다이렉트는_옮겨_갈_주소만_읽고_본문은_읽지_않는다() throws Exception {
		HttpGet.Response response = get(out -> out.write(ascii(
				"HTTP/1.1 302 Found\r\nLOCATION: https://cdn.example.com/cat.jpg\r\nContent-Length: 4\r\n\r\nbody")));

		assertThat(response.status()).isEqualTo(302);
		assertThat(response.location()).isEqualTo("https://cdn.example.com/cat.jpg");
		assertThat(response.body()).isNull();
	}

	@Test
	void 상한보다_1바이트라도_크면_실패한다_Content_Length가_있을_때() {
		assertThatThrownBy(() -> get(out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: " + (MAX_BYTES + 1) + "\r\n\r\n"));
			out.write(new byte[MAX_BYTES + 1]);
		})).isInstanceOf(UrlDownloadException.class).hasMessageContaining("크기 상한");
	}

	@Test
	void 상한과_같은_크기는_받는다() throws Exception {
		HttpGet.Response response = get(out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: " + MAX_BYTES + "\r\n\r\n"));
			out.write(new byte[MAX_BYTES]);
		});

		assertThat(response.body()).hasSize(MAX_BYTES);
	}

	// 서버가 Content-Length를 작게 말해도 속지 않는다: 말한 만큼만 읽으므로 상한을 넘겨 받을 길이 없다.
	// 크게 말하거나 아예 말하지 않아도, 세는 것은 실제로 받은 바이트다.
	@Test
	void Content_Length가_없는_응답도_상한에서_멈춘다_끝없이_보내는_서버() {
		long started = System.nanoTime();

		assertThatThrownBy(() -> get(out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\n\r\n"));
			// 받는 쪽이 끊을 때까지 계속 보낸다.
			while (true) {
				out.write(new byte[500]);
			}
		})).isInstanceOf(UrlDownloadException.class).hasMessageContaining("크기 상한");
		// 시간 상한(5초)에 걸린 것이 아니라 크기에서 멈췄다.
		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
	}

	@Test
	void 조각으로_보내는_응답도_상한에서_멈춘다() {
		assertThatThrownBy(() -> get(out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"));
			while (true) {
				out.write(ascii("1f4\r\n"));
				out.write(new byte[500]);
				out.write(ascii("\r\n"));
			}
		})).isInstanceOf(UrlDownloadException.class).hasMessageContaining("크기 상한");
	}

	// 서버가 작다고 말하는 것은 믿지 않지만(받은 바이트로 센다), 크다고 말하면 받기 전에 그만둔다.
	@Test
	void 서버가_상한보다_크다고_말하면_본문을_기다리지_않고_그만둔다() {
		long started = System.nanoTime();

		assertThatThrownBy(() -> get(out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: " + (MAX_BYTES + 1) + "\r\n\r\n"));
			out.flush();
			// 본문은 보내지 않고 연결만 붙잡는다.
			Thread.sleep(3000);
		})).isInstanceOf(UrlDownloadException.class).hasMessageContaining("크기 상한");
		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
	}

	// 본문을 모으는 버퍼는 작게 시작해 커진다. 커지는 동안에도 한 바이트도 틀리지 않아야 한다.
	@Test
	void 길이를_말하지_않는_큰_본문도_받은_그대로_모은다() throws Exception {
		byte[] sent = new byte[50_000];
		new java.util.Random(17).nextBytes(sent);

		HttpGet.Response chunked = get(Duration.ofSeconds(5), 100_000, out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"));
			for (int from = 0; from < sent.length; from += 7001) {
				int count = Math.min(7001, sent.length - from);
				out.write(ascii(Integer.toHexString(count) + "\r\n"));
				out.write(sent, from, count);
				out.write(ascii("\r\n"));
			}
			out.write(ascii("0\r\n\r\n"));
		});
		assertThat(chunked.body()).isEqualTo(sent);
		server.close();

		HttpGet.Response untilClose = get(Duration.ofSeconds(5), 100_000, out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\n\r\n"));
			out.write(sent);
		});
		assertThat(untilClose.body()).isEqualTo(sent);
		server.close();

		HttpGet.Response withLength = get(Duration.ofSeconds(5), 100_000, out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: " + sent.length + "\r\n\r\n"));
			out.write(sent);
		});
		assertThat(withLength.body()).isEqualTo(sent);
	}

	@Test
	void 길이를_말하지_않는_본문이_딱_상한이면_받고_1바이트_더_오면_실패한다() throws Exception {
		HttpGet.Response exact = get(Duration.ofSeconds(5), 100_000, out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\n\r\n"));
			out.write(new byte[100_000]);
		});
		assertThat(exact.body()).hasSize(100_000);
		server.close();

		assertThatThrownBy(() -> get(Duration.ofSeconds(5), 100_000, out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\n\r\n"));
			out.write(new byte[100_001]);
		})).isInstanceOf(UrlDownloadException.class).hasMessageContaining("크기 상한");
	}

	@Test
	void 조금씩_끊어_보내_읽기_한_번은_빨리_끝나도_전체가_시간_상한을_넘으면_실패한다() {
		long started = System.nanoTime();

		// 0.1초마다 1바이트. 읽기 한 번은 0.1초면 끝나지만 100바이트를 다 받으려면 10초가 걸린다.
		assertThatThrownBy(() -> get(Duration.ofMillis(500), out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n"));
			for (int i = 0; i < 100; i++) {
				out.write('x');
				out.flush();
				Thread.sleep(100);
			}
		})).isInstanceOf(SocketTimeoutException.class);
		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
	}

	@Test
	void 머리글을_조금씩_끊어_보내도_전체_시간_상한에_걸린다() {
		assertThatThrownBy(() -> get(Duration.ofMillis(500), out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\n"));
			for (int i = 0; i < 100; i++) {
				out.write(ascii("X-Slow: 1\r\n"));
				out.flush();
				Thread.sleep(100);
			}
		})).isInstanceOf(SocketTimeoutException.class);
	}

	@Test
	void 본문이_Content_Length보다_짧게_끊기면_실패한다() {
		assertThatThrownBy(() -> get(out -> out.write(ascii("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nshort"))))
			.isInstanceOf(UrlDownloadException.class)
			.hasMessageContaining("끊김");
	}

	@Test
	void HTTP가_아닌_응답은_실패한다() {
		// 다른 서비스(SSH)의 포트에 닿은 경우. 응답을 해석하려 들지 않는다.
		assertThatThrownBy(() -> get(out -> out.write(ascii("SSH-2.0-OpenSSH_9.6\r\n"))))
			.isInstanceOf(UrlDownloadException.class)
			.hasMessageContaining("HTTP 응답이 아님");
	}

	@Test
	void 머리글이_끝없이_오면_상한에서_그만둔다() {
		assertThatThrownBy(() -> get(out -> {
			out.write(ascii("HTTP/1.1 200 OK\r\n"));
			while (true) {
				out.write(ascii("X-Padding: " + "a".repeat(1000) + "\r\n"));
			}
		})).isInstanceOf(UrlDownloadException.class).hasMessageContaining("머리글");
	}

	@Test
	void 임시_응답만_끝없이_보내도_머리글_상한에서_그만둔다() {
		assertThatThrownBy(() -> get(out -> {
			while (true) {
				out.write(ascii("HTTP/1.1 100 Continue\r\n\r\n"));
			}
		})).isInstanceOf(UrlDownloadException.class).hasMessageContaining("머리글");
	}

	@Test
	void 조각의_크기가_16진수가_아니면_실패한다() {
		assertThatThrownBy(() -> get(
				out -> out.write(ascii("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n-5\r\nhello\r\n0\r\n\r\n"))))
			.isInstanceOf(UrlDownloadException.class);
	}

	private HttpGet.Response get(Script script) throws IOException {
		return get(Duration.ofSeconds(5), script);
	}

	private HttpGet.Response get(Duration readTimeout, Script script) throws IOException {
		return get(readTimeout, MAX_BYTES, script);
	}

	private HttpGet.Response get(Duration readTimeout, int maxBytes, Script script) throws IOException {
		server = new ScriptedServer(script);
		try (Socket socket = server.connect()) {
			return HttpGet.send(socket, ADDRESS, System.nanoTime() + readTimeout.toNanos(), maxBytes);
		}
	}

	private static byte[] ascii(String text) {
		return text.getBytes(StandardCharsets.US_ASCII);
	}

}
