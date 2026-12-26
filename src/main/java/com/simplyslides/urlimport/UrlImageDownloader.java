package com.simplyslides.urlimport;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Set;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * 사용자가 준 주소에서 파일을 내려받는다. 사용자가 준 주소를 서버가 대신 여는 일은 내부망 공격(SSRF)의 통로라서,
 * 주소마다(처음 주소와 리다이렉트로 옮겨 간 주소 모두) 같은 순서를 지킨다.
 *
 * 1) 주소의 형식을 본다(parse): http·https, 기본 포트, user@host 꼴이 아님.
 * 2) 이름을 IP로 푼다. 한 번만 푼다.
 * 3) 풀린 IP가 모두 공개 인터넷 주소인지 본다(PublicAddress). 하나라도 아니면 연결하지 않는다.
 * 4) 3에서 검사한 바로 그 IP 객체로 연결한다. 이름을 다시 풀지 않는다.
 *    검사와 연결 사이에 DNS의 답이 바뀌어도(DNS rebinding) 연결은 검사한 주소로 간다.
 * 5) 응답이 리다이렉트면 따라가지 않고 옮겨 갈 주소를 받아서 1부터 다시 한다. 정해진 횟수까지만.
 *
 * 시간, 크기, 리다이렉트 수에 상한이 있다(UrlImportProperties). 파일 형식은 여기서 보지 않는다.
 * 응답의 Content-Type은 믿지 않고, 받은 파일의 앞부분을 이미지 처리가 본다(업로드와 같은 검사).
 */
@Component
public class UrlImageDownloader {

	/** 요청으로 받는 주소의 길이 상한(글자 수). */
	public static final int MAX_URL_LENGTH = 2000;

	private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);

	private final OutboundNetwork network;

	private final UrlImportProperties limits;

	// JDK의 기본 TLS 설정(신뢰하는 인증 기관 목록)을 쓴다.
	private final SSLSocketFactory tls = (SSLSocketFactory) SSLSocketFactory.getDefault();

	public UrlImageDownloader(OutboundNetwork network, UrlImportProperties limits) {
		this.network = network;
		this.limits = limits;
	}

	/**
	 * 주소의 형식을 본다. 통과한 주소만 돌려준다. 이름을 풀거나 접속하지 않는다.
	 * 주소는 여기서 한 번만 읽는다. 이름 풀이, 연결, Host 머리글이 모두 이 결과의 같은 호스트를 쓴다(주소를 두 번 다르게 읽지 않는다).
	 *
	 * @throws UrlDownloadException http·https가 아님, 호스트를 읽을 수 없음, user@host 꼴, 기본 포트가 아님, 너무 김
	 */
	public static URI parse(String url) {
		if (url.length() > MAX_URL_LENGTH) {
			throw failed("주소가 " + MAX_URL_LENGTH + "자를 넘음");
		}
		URI uri;
		try {
			// 한글 같은 글자는 %로 바꾼 모양으로 맞춘다(요청 줄에는 ASCII만 쓴다).
			uri = new URI(new URI(url.strip()).toASCIIString());
		}
		catch (URISyntaxException unreadable) {
			throw failed("주소를 읽지 못함");
		}
		String scheme = uri.getScheme();
		if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
			throw failed("http·https 주소가 아님");
		}
		// 자바의 URI는 호스트로 읽을 수 없는 글자(10진수 하나로 쓴 주소, 밑줄, 한글 도메인)면 호스트를 비워 둔다.
		if (uri.getHost() == null || uri.getHost().isEmpty()) {
			throw failed("주소에서 호스트를 읽지 못함");
		}
		// http://example.com@10.0.0.1/ 의 호스트는 10.0.0.1이다. 사람 눈에 다르게 보이는 꼴은 받지 않는다.
		if (uri.getUserInfo() != null) {
			throw failed("user@host 꼴의 주소");
		}
		// 포트를 고를 수 있으면 우리 서버를 시켜 남의 서버의 포트를 하나씩 두드려 볼 수 있다.
		if (uri.getPort() != -1 && uri.getPort() != defaultPort(uri)) {
			throw failed("기본 포트(80, 443)가 아님");
		}
		return uri;
	}

	/**
	 * @param start parse를 통과한 주소
	 * @throws UrlDownloadException 공개 인터넷 주소가 아님(blockedAddress), 그 밖의 모든 실패(시간, 크기, 리다이렉트, 200이 아닌 응답)
	 */
	public byte[] download(URI start) {
		int maxBytes = Math.toIntExact(limits.maxSize().toBytes());
		URI current = start;
		// 첫 연결이 되면 정해지는 시각(그 전에는 비어 있다). 그 뒤의 모든 일(TLS, 응답 읽기, 리다이렉트를 따라가며 다시 풀고 연결하기)이
		// 이 시각 안에 끝나야 한다.
		Long readDeadline = null;
		for (int redirects = 0;; redirects++) {
			HttpGet.Response response;
			try {
				InetAddress address = resolvePublic(current, connectBudget(readDeadline));
				try (Socket connection = network.connect(address, port(current), connectBudget(readDeadline))) {
					if (readDeadline == null) {
						readDeadline = System.nanoTime() + limits.readTimeout().toNanos();
					}
					response = HttpGet.send(secure(connection, current, readDeadline), current, readDeadline, maxBytes);
				}
			}
			catch (SocketTimeoutException tooSlow) {
				throw failed("시간 초과");
			}
			catch (UnknownHostException unknown) {
				throw failed("이름을 풀지 못함");
			}
			catch (SSLException insecure) {
				throw failed("TLS 연결 실패(" + insecure.getClass().getSimpleName() + ")");
			}
			catch (IOException broken) {
				// 예외 메시지에는 상대가 보낸 글자가 섞일 수 있어서 옮기지 않는다. 종류만 남긴다.
				throw failed("연결 실패(" + broken.getClass().getSimpleName() + ")");
			}
			if (response.status() == 200) {
				return response.body();
			}
			if (!REDIRECTS.contains(response.status()) || response.location() == null) {
				throw failed("서버가 HTTP " + response.status());
			}
			if (redirects == limits.maxRedirects()) {
				throw failed("리다이렉트가 " + limits.maxRedirects() + "번을 넘음");
			}
			// 옮겨 갈 주소도 처음 주소와 같은 검사를 처음부터 받는다. Location은 상대 주소일 수 있어서 지금 주소를 기준으로 푼다.
			current = parse(redirectTarget(current, response.location()));
		}
	}

	// 이름을 풀고, 풀린 IP가 모두 공개 인터넷 주소일 때만 연결할 IP를 돌려준다.
	private InetAddress resolvePublic(URI uri, Duration budget) throws IOException {
		InetAddress[] addresses = network.resolve(hostName(uri), budget);
		if (addresses.length == 0) {
			throw new UnknownHostException();
		}
		// 하나라도 내부 주소면 연결하지 않는다. 공개 주소와 내부 주소를 함께 답하는 이름은 정상적인 이미지 서버가 아니다.
		for (InetAddress address : addresses) {
			if (!PublicAddress.allows(address)) {
				throw new UrlDownloadException("공개 인터넷 주소가 아님(" + uri.getHost() + ")", true);
			}
		}
		return addresses[0];
	}

	/**
	 * https면 연결된 소켓 위에 TLS를 올린다. 인증서는 주소의 이름으로 확인한다(연결은 IP로 했지만 확인은 이름으로 한다).
	 * 이름은 인증서 확인과 SNI(어느 사이트인지 서버에 알리는 값)에만 쓰인다. 여기서도 이름을 다시 풀지 않는다.
	 */
	private Socket secure(Socket connection, URI uri, long readDeadline) throws IOException {
		if (!uri.getScheme().equalsIgnoreCase("https")) {
			return connection;
		}
		SSLSocket secured = (SSLSocket) tls.createSocket(connection, hostName(uri), port(uri), true);
		SSLParameters parameters = secured.getSSLParameters();
		// 인증서의 이름이 주소의 이름과 같은지 확인하게 한다. 소켓으로 직접 쓸 때는 기본으로 켜져 있지 않다.
		parameters.setEndpointIdentificationAlgorithm("HTTPS");
		secured.setSSLParameters(parameters);
		secured.setSoTimeout(Math.toIntExact(Math.max(1, remaining(readDeadline).toMillis())));
		secured.startHandshake();
		return secured;
	}

	// 이름 풀이와 연결에 쓸 수 있는 시간. 첫 연결 전에는 연결 시간 상한 그대로, 그 뒤에는 남은 읽기 시간을 넘지 않는다.
	private Duration connectBudget(@Nullable Long readDeadline) throws SocketTimeoutException {
		if (readDeadline == null) {
			return limits.connectTimeout();
		}
		Duration left = remaining(readDeadline);
		return left.compareTo(limits.connectTimeout()) < 0 ? left : limits.connectTimeout();
	}

	private static Duration remaining(long deadlineNanos) throws SocketTimeoutException {
		long left = deadlineNanos - System.nanoTime();
		if (left <= 0) {
			throw new SocketTimeoutException("읽기 시간 초과");
		}
		return Duration.ofNanos(left);
	}

	private static String redirectTarget(URI current, String location) {
		try {
			return current.resolve(new URI(location)).toString();
		}
		catch (URISyntaxException unreadable) {
			throw failed("리다이렉트 주소를 읽지 못함");
		}
	}

	// IPv6 주소를 그대로 적은 주소는 URI가 대괄호째 돌려준다([2606:4700::1111]). 이름 풀이와 TLS에는 대괄호 없이 준다.
	private static String hostName(URI uri) {
		String host = uri.getHost();
		return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
	}

	private static int port(URI uri) {
		return uri.getPort() == -1 ? defaultPort(uri) : uri.getPort();
	}

	private static int defaultPort(URI uri) {
		return uri.getScheme().equalsIgnoreCase("https") ? 443 : 80;
	}

	private static UrlDownloadException failed(String reason) {
		return new UrlDownloadException(reason, false);
	}

}
