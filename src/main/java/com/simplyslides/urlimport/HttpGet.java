package com.simplyslides.urlimport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.Nullable;

/**
 * 이미 연결된 소켓 하나로 GET 한 번(HTTP/1.1). 리다이렉트를 따라가지 않고, 연결을 다시 쓰지 않는다.
 *
 * HTTP 클라이언트 라이브러리 대신 소켓에 직접 쓰는 이유: JDK의 HttpClient는 주소의 이름을 스스로 풀어서 연결한다.
 * 우리가 검사한 IP와 클라이언트가 다시 풀어 얻은 IP가 다를 수 있다(DNS rebinding). 검사한 IP에 연결한 소켓을 넘겨받아 쓰면 그 틈이 없다.
 * 대신 응답 읽기를 직접 한다. 필요한 만큼만 한다: 상태 줄, 머리글, 본문(길이가 정해진 것, 조각으로 오는 것, 연결이 끝날 때까지 오는 것).
 * 상대는 믿을 수 없는 서버다. 머리글 크기, 본문 크기, 전체 시간에 상한이 있고, 모양이 어긋나면 그만둔다.
 */
final class HttpGet {

	/** 200이면 body가 있다. 그 밖의 상태면 본문을 읽지 않고, 리다이렉트면 location에 옮겨 갈 주소가 있다. */
	record Response(int status, @Nullable String location, byte @Nullable [] body) {
	}

	// 서비스 이름만 알린다. 일부 CDN은 User-Agent가 없는 요청을 거절한다.
	private static final String USER_AGENT = "SimplySlides-ImageImport/1.0";

	// 상태 줄과 머리글 전체의 크기 상한. 넘으면 그만둔다(머리글을 끝없이 보내는 서버).
	private static final int MAX_HEAD_BYTES = 16 * 1024;

	// 조각(chunk)의 크기를 적은 줄 하나의 길이 상한.
	private static final int MAX_CHUNK_LINE_BYTES = 256;

	private HttpGet() {
	}

	/**
	 * @param deadlineNanos 이 시각(System.nanoTime 기준)까지 응답을 다 읽어야 한다. 읽기 한 번이 아니라 전체의 상한이다
	 * @param maxBytes 본문 크기 상한. 이보다 1바이트 더 읽히면 그만 받고 실패한다. 서버가 말한 Content-Length는 믿지 않는다
	 * @throws UrlDownloadException 본문이 상한을 넘음, HTTP 응답이 아님, 본문이 중간에 끊김
	 * @throws SocketTimeoutException 시간 안에 다 읽지 못함
	 */
	static Response send(Socket socket, URI uri, long deadlineNanos, int maxBytes) throws IOException {
		socket.getOutputStream().write(request(uri).getBytes(StandardCharsets.US_ASCII));
		socket.getOutputStream().flush();

		Input in = new Input(socket, deadlineNanos);
		in.lineBudget = MAX_HEAD_BYTES;
		while (true) {
			int status = status(in.line());
			Map<String, String> headers = headers(in);
			if (status >= 100 && status < 200) {
				// 임시 응답(100 Continue, 103 Early Hints). 진짜 응답이 뒤에 온다. 머리글 상한은 이어서 센다.
				continue;
			}
			if (status != 200) {
				return new Response(status, headers.get("location"), null);
			}
			return new Response(status, null, body(in, headers, maxBytes));
		}
	}

	// 주소의 경로와 쿼리는 이미 인코딩된 글자 그대로 보낸다(URI가 줄바꿈과 공백을 받지 않으므로 머리글이 끼어들 수 없다).
	// 압축하지 말라고 하고(identity), 응답이 끝나면 연결을 닫으라고 한다(close).
	private static String request(URI uri) {
		String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
		String target = uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
		return "GET " + target + " HTTP/1.1\r\n" + "Host: " + uri.getHost() + "\r\n" + "User-Agent: " + USER_AGENT
				+ "\r\n" + "Accept: image/jpeg, image/png, image/webp, */*;q=0.1\r\n" + "Accept-Encoding: identity\r\n"
				+ "Connection: close\r\n\r\n";
	}

	// "HTTP/1.1 200 OK"
	private static int status(String statusLine) {
		String[] parts = statusLine.split(" ", 3);
		if (parts.length < 2 || !parts[0].startsWith("HTTP/1.") || !parts[1].matches("\\d{3}")) {
			throw malformed("HTTP 응답이 아님");
		}
		return Integer.parseInt(parts[1]);
	}

	// 빈 줄이 나올 때까지. 이름은 소문자로 맞춘다. 같은 이름이 또 오면 뒤의 것을 쓴다.
	private static Map<String, String> headers(Input in) throws IOException {
		Map<String, String> headers = new HashMap<>();
		for (String line = in.line(); !line.isEmpty(); line = in.line()) {
			int colon = line.indexOf(':');
			if (colon > 0) {
				headers.put(line.substring(0, colon).strip().toLowerCase(Locale.ROOT), line.substring(colon + 1).strip());
			}
		}
		return headers;
	}

	/**
	 * 본문이 어디서 끝나는지는 서버가 정한다: 조각으로 보내거나(chunked), 길이를 말하거나(Content-Length), 연결을 닫거나.
	 * Content-Length는 "어디까지가 본문인가"를 아는 데만 쓴다. 크기 상한은 실제로 받은 바이트로 센다.
	 * 다만 서버가 스스로 상한보다 크다고 말하면 받기 전에 그만둔다(크다는 말은 믿어도 손해가 없다).
	 */
	private static byte[] body(Input in, Map<String, String> headers, int maxBytes) throws IOException {
		String transferEncoding = headers.get("transfer-encoding");
		String contentLength = headers.get("content-length");
		Body body;
		if (transferEncoding != null && transferEncoding.toLowerCase(Locale.ROOT).contains("chunked")) {
			body = new Body(0, maxBytes);
			while (true) {
				in.lineBudget = MAX_CHUNK_LINE_BYTES;
				long size = chunkSize(in.line());
				if (size == 0) {
					break;
				}
				copy(in, body, size);
				in.lineBudget = MAX_CHUNK_LINE_BYTES;
				if (!in.line().isEmpty()) {
					throw malformed("조각의 끝이 어긋남");
				}
			}
		}
		else if (contentLength != null) {
			if (!contentLength.matches("\\d{1,18}")) {
				throw malformed("Content-Length를 읽지 못함");
			}
			long length = Long.parseLong(contentLength);
			if (length > maxBytes) {
				throw tooLarge(maxBytes);
			}
			// 말한 길이만큼만 자리를 잡는다. 그보다 더 보내도 말한 만큼만 읽는다.
			body = new Body((int) length, maxBytes);
			copy(in, body, length);
		}
		else {
			body = new Body(0, maxBytes);
			copy(in, body, Long.MAX_VALUE);
		}
		if (body.size > maxBytes) {
			throw tooLarge(maxBytes);
		}
		return body.toArray();
	}

	// 조각의 크기는 16진수다. 뒤에 ";이름=값"이 붙을 수 있다.
	private static long chunkSize(String line) {
		int semicolon = line.indexOf(';');
		String hex = (semicolon < 0 ? line : line.substring(0, semicolon)).strip();
		if (!hex.matches("[0-9a-fA-F]{1,15}")) {
			throw malformed("조각의 크기를 읽지 못함");
		}
		return Long.parseLong(hex, 16);
	}

	/**
	 * 본문을 count바이트 옮긴다(Long.MAX_VALUE면 연결이 끝날 때까지).
	 * 모은 것이 상한보다 1바이트 많아지면 그만 받는다. 그 1바이트가 "상한을 넘는 파일"이라는 증거다.
	 */
	private static void copy(Input in, Body body, long count) throws IOException {
		long left = count;
		while (left > 0) {
			if (body.room() == 0) {
				throw tooLarge(body.limit - 1);
			}
			int moved = in.moveTo(body, (int) Math.min(left, body.room()));
			if (moved < 0) {
				if (count == Long.MAX_VALUE) {
					return;
				}
				throw malformed("본문이 중간에 끊김");
			}
			left -= moved;
		}
	}

	private static UrlDownloadException tooLarge(int maxBytes) {
		return new UrlDownloadException("크기 상한(" + maxBytes / (1024 * 1024) + "MB) 초과", false);
	}

	private static UrlDownloadException malformed(String reason) {
		return new UrlDownloadException("응답을 읽지 못함(" + reason + ")", false);
	}

	/**
	 * 본문을 모으는 곳. 상한보다 1바이트 많은 데까지만 커진다.
	 * 길이를 아는 본문은 처음부터 그만큼만 잡아서, 다 받은 배열을 복사 없이 그대로 돌려준다(20MB를 두 벌 만들지 않는다).
	 * 길이를 모르는 본문은 두 배씩 키운다. 키우는 순간에만 잠깐 두 벌이 있다.
	 */
	private static final class Body {

		// 상한 + 1바이트.
		private final int limit;

		private byte[] bytes;

		private int size;

		Body(int expected, int maxBytes) {
			this.limit = maxBytes + 1;
			this.bytes = new byte[Math.min(Math.max(expected, 8 * 1024), limit)];
		}

		int room() {
			return limit - size;
		}

		void write(byte[] from, int offset, int count) {
			if (size + count > bytes.length) {
				bytes = Arrays.copyOf(bytes, (int) Math.min(Math.max(bytes.length * 2L, size + count), limit));
			}
			System.arraycopy(from, offset, bytes, size, count);
			size += count;
		}

		byte[] toArray() {
			return size == bytes.length ? bytes : Arrays.copyOf(bytes, size);
		}

	}

	/**
	 * 소켓에서 읽는 곳. 읽기 전마다 "끝나야 하는 시각까지 남은 시간"을 소켓의 읽기 시간 상한으로 건다.
	 * 시간 상한을 읽기 한 번에만 걸면, 1바이트씩 천천히 보내는 서버는 읽기마다 상한을 새로 받아 끝없이 끌 수 있다.
	 */
	private static final class Input {

		private final Socket socket;

		private final InputStream stream;

		private final long deadlineNanos;

		private final byte[] buffer = new byte[8 * 1024];

		private int position;

		private int limit;

		// line()이 더 읽어도 되는 바이트 수. 부르는 쪽이 정한다.
		private int lineBudget;

		Input(Socket socket, long deadlineNanos) throws IOException {
			this.socket = socket;
			this.stream = socket.getInputStream();
			this.deadlineNanos = deadlineNanos;
		}

		// 버퍼를 다 썼으면 소켓에서 더 읽는다. 연결이 끝났으면 false.
		private boolean fill() throws IOException {
			if (position < limit) {
				return true;
			}
			long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
			if (remainingMillis <= 0) {
				throw new SocketTimeoutException("읽기 시간 초과");
			}
			socket.setSoTimeout((int) Math.min(remainingMillis, Integer.MAX_VALUE));
			limit = stream.read(buffer, 0, buffer.length);
			position = 0;
			return limit > 0;
		}

		/** 줄 하나를 읽는다(끝의 CRLF는 뺀다). 줄이 끝나기 전에 연결이 끝나거나 lineBudget을 넘으면 그만둔다. */
		String line() throws IOException {
			ByteArrayOutputStream line = new ByteArrayOutputStream(64);
			while (true) {
				if (!fill()) {
					throw malformed("응답이 중간에 끊김");
				}
				if (lineBudget-- <= 0) {
					throw malformed("머리글이 너무 김");
				}
				byte next = buffer[position++];
				if (next == '\n') {
					String text = line.toString(StandardCharsets.ISO_8859_1);
					return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
				}
				line.write(next);
			}
		}

		/** 본문을 max바이트까지 옮기고 옮긴 수를 돌려준다. 연결이 끝났으면 -1. */
		int moveTo(Body body, int max) throws IOException {
			if (!fill()) {
				return -1;
			}
			int count = Math.min(limit - position, max);
			body.write(buffer, position, count);
			position += count;
			return count;
		}

	}

}
