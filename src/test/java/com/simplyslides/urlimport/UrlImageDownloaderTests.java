package com.simplyslides.urlimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.unit.DataSize;

import com.simplyslides.support.FakeInternet;
import com.simplyslides.support.FakeWeb;
import com.simplyslides.support.FakeWeb.Reply;
import com.simplyslides.support.FakeWeb.Request;

/**
 * Issue #17 완료 조건: 주소 검사와 내려받기 (docs/acceptance.md 5절).
 * Spring 없이 내려받기 코드만 본다. 가짜 웹 서버는 이 컴퓨터(루프백)에 뜨고, 가짜 인터넷이 "공개 IP로 가는 연결"을 그 서버에 꽂는다.
 * 주소를 검사하는 규칙은 운영 코드 그대로다. 가짜 인터넷이 내부 IP로 풀어 준 이름은 실제로 차단된다.
 */
class UrlImageDownloaderTests {

	// 가짜 웹 서버가 쓰는 공개 IP. 실제로 이 주소에 접속하지 않는다(가짜 인터넷이 연결을 가로챈다).
	static final String PUBLIC_IP = "93.184.216.34";

	static final byte[] IMAGE = "이미지인 셈 치는 바이트".getBytes();

	FakeInternet internet = new FakeInternet();

	FakeWeb web = new FakeWeb();

	// 연결 3초, 읽기 1초(테스트가 오래 기다리지 않게 줄였다), 1MB, 리다이렉트 3번.
	UrlImageDownloader downloader = new UrlImageDownloader(internet, limits(Duration.ofSeconds(3), Duration.ofSeconds(1)));

	@BeforeEach
	void setUp() {
		internet.name("images.example.com", PUBLIC_IP);
		internet.serve(PUBLIC_IP, web.port());
		web.replies(request -> Reply.image(IMAGE));
	}

	@AfterEach
	void tearDown() {
		web.close();
	}

	@Test
	void 공개_주소의_이미지를_내려받는다_Host에는_주소의_이름이_간다() {
		byte[] bytes = downloader.download(UrlImageDownloader.parse("http://images.example.com/photos/cat.jpg?size=large"));

		assertThat(bytes).isEqualTo(IMAGE);
		assertThat(web.requests()).containsExactly(new Request("images.example.com", "/photos/cat.jpg?size=large"));
		// 이름은 한 번 풀었고, 풀린 그 IP의 80번에 연결했다.
		assertThat(internet.lookups()).containsExactly("images.example.com");
		assertThat(internet.connections()).containsExactly(PUBLIC_IP + ":80");
	}

	@ParameterizedTest
	@ValueSource(strings = { "127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.0.1", "169.254.169.254", "::1", "fc00::1" })
	void 내부_주소로_해석되는_주소는_BLOCKED_ADDRESS로_실패하고_연결하지_않는다(String internalIp) {
		// 글자로는 평범한 공개 도메인이다. 풀어 봐야 내부 주소인 줄 안다.
		internet.name("looks-public.example.com", internalIp);

		UrlDownloadException blocked = catchThrowableOfType(UrlDownloadException.class,
				() -> downloader.download(UrlImageDownloader.parse("http://looks-public.example.com/logo.png")));

		assertThat(blocked.blockedAddress()).isTrue();
		assertThat(internet.connections()).isEmpty();
	}

	@Test
	void 이름이_IP_여러_개로_풀릴_때_하나라도_내부_주소면_BLOCKED_ADDRESS이고_어디에도_연결하지_않는다() {
		internet.name("mixed.example.com", PUBLIC_IP, "10.0.0.7");

		UrlDownloadException blocked = catchThrowableOfType(UrlDownloadException.class,
				() -> downloader.download(UrlImageDownloader.parse("http://mixed.example.com/a.png")));

		assertThat(blocked.blockedAddress()).isTrue();
		assertThat(internet.connections()).isEmpty();
	}

	// DNS rebinding: 검사할 때는 공개 주소를, 그 뒤에는 내부 주소를 답하는 DNS.
	@Test
	void 검사한_IP로_연결한다_DNS의_답이_그_뒤에_내부_주소로_바뀌어도_이름을_다시_풀지_않는다() {
		internet.nameChanges("rebind.example.com", PUBLIC_IP, "127.0.0.1");

		byte[] bytes = downloader.download(UrlImageDownloader.parse("http://rebind.example.com/a.jpg"));

		assertThat(bytes).isEqualTo(IMAGE);
		// 한 번만 풀었다. 연결할 때 다시 풀었다면 두 번째 답(127.0.0.1)을 받았을 것이다.
		assertThat(internet.lookups()).containsExactly("rebind.example.com");
		assertThat(internet.connections()).containsExactly(PUBLIC_IP + ":80");
	}

	@Test
	void 리다이렉트로_같은_이름에_다시_갈_때는_다시_풀고_다시_검사한다() {
		internet.nameChanges("rebind.example.com", PUBLIC_IP, "127.0.0.1");
		web.replies(request -> Reply.redirect("http://rebind.example.com/again"));

		UrlDownloadException blocked = catchThrowableOfType(UrlDownloadException.class,
				() -> downloader.download(UrlImageDownloader.parse("http://rebind.example.com/a.jpg")));

		// 두 번째 풀이의 답이 내부 주소라서, 연결은 처음 한 번뿐이다.
		assertThat(blocked.blockedAddress()).isTrue();
		assertThat(internet.lookups()).containsExactly("rebind.example.com", "rebind.example.com");
		assertThat(internet.connections()).containsExactly(PUBLIC_IP + ":80");
	}

	@Test
	void 공개_주소가_메타데이터_주소로_리다이렉트하면_BLOCKED_ADDRESS이고_그_주소에는_연결하지_않는다() {
		web.replies(request -> Reply.redirect("http://169.254.169.254/latest/meta-data/iam/security-credentials/"));

		UrlDownloadException blocked = catchThrowableOfType(UrlDownloadException.class,
				() -> downloader.download(UrlImageDownloader.parse("http://images.example.com/a.jpg")));

		assertThat(blocked.blockedAddress()).isTrue();
		assertThat(internet.connections()).containsExactly(PUBLIC_IP + ":80");
	}

	@Test
	void 리다이렉트는_3번까지_따라가고_상대_주소도_지금_주소를_기준으로_푼다() {
		web.replies(request -> switch (request.target()) {
			case "/a/1" -> Reply.redirect("2");
			case "/a/2" -> Reply.redirect("/b/3");
			case "/b/3" -> Reply.redirect("http://images.example.com/final.jpg");
			default -> Reply.image(IMAGE);
		});

		byte[] bytes = downloader.download(UrlImageDownloader.parse("http://images.example.com/a/1"));

		assertThat(bytes).isEqualTo(IMAGE);
		assertThat(web.requests()).extracting(Request::target).containsExactly("/a/1", "/a/2", "/b/3", "/final.jpg");
	}

	@Test
	void 리다이렉트가_4번_이어지면_네_번째는_따라가지_않고_실패한다() {
		web.replies(request -> Reply.redirect("/next"));

		UrlDownloadException failed = catchThrowableOfType(UrlDownloadException.class,
				() -> downloader.download(UrlImageDownloader.parse("http://images.example.com/start")));

		assertThat(failed.blockedAddress()).isFalse();
		assertThat(failed).hasMessageContaining("리다이렉트");
		// 처음 1번 + 따라간 3번.
		assertThat(web.requests()).hasSize(4);
	}

	@ParameterizedTest
	@ValueSource(strings = { "ftp://images.example.com/a.jpg", "file:///etc/passwd", "http://images.example.com:8080/a.jpg",
			"http://user@images.example.com/a.jpg", "gopher://images.example.com/", "http://exa mple.com/" })
	void 리다이렉트가_옮겨_간_주소의_형식이_틀리면_실패하고_거기에는_연결하지_않는다(String location) {
		web.replies(request -> Reply.redirect(location));

		UrlDownloadException failed = catchThrowableOfType(UrlDownloadException.class,
				() -> downloader.download(UrlImageDownloader.parse("http://images.example.com/a.jpg")));

		assertThat(failed.blockedAddress()).isFalse();
		assertThat(internet.connections()).containsExactly(PUBLIC_IP + ":80");
	}

	@ParameterizedTest
	@ValueSource(ints = { 404, 500, 204, 304 })
	void 응답이_200이_아니면_실패한다(int status) {
		web.replies(request -> Reply.status(status));

		assertThatThrownBy(() -> downloader.download(UrlImageDownloader.parse("http://images.example.com/a.jpg")))
			.isInstanceOf(UrlDownloadException.class)
			.hasMessageContaining("HTTP " + status);
	}

	@Test
	void 읽기_시간_상한은_리다이렉트를_따라가는_시간까지_합친_전체다() {
		// 응답 하나는 0.4초로 상한(1초) 안이다. 리다이렉트 3번을 따라가면 합이 1.6초다.
		web.replies(request -> (request.target().equals("/final") ? Reply.image(IMAGE)
				: Reply.redirect(request.target().length() < "/a/a/a".length() ? request.target() + "/a" : "/final"))
			.after(Duration.ofMillis(400)));

		assertThatThrownBy(() -> downloader.download(UrlImageDownloader.parse("http://images.example.com/a")))
			.isInstanceOf(UrlDownloadException.class)
			.hasMessageContaining("시간 초과");
	}

	@Test
	void 이름_풀이가_연결_시간_상한을_넘으면_실패한다() {
		UrlImageDownloader impatient = new UrlImageDownloader(internet, limits(Duration.ofMillis(300), Duration.ofSeconds(1)));
		internet.slowName("slow-dns.example.com", Duration.ofSeconds(3), PUBLIC_IP);
		long started = System.nanoTime();

		assertThatThrownBy(() -> impatient.download(UrlImageDownloader.parse("http://slow-dns.example.com/a.jpg")))
			.isInstanceOf(UrlDownloadException.class)
			.hasMessageContaining("시간 초과");
		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
		assertThat(internet.connections()).isEmpty();
	}

	@Test
	void 없는_이름은_내려받기_실패다_차단이_아니다() {
		UrlDownloadException failed = catchThrowableOfType(UrlDownloadException.class,
				() -> downloader.download(UrlImageDownloader.parse("http://no-such-host.example.com/a.jpg")));

		assertThat(failed.blockedAddress()).isFalse();
		assertThat(failed).hasMessageContaining("이름을 풀지 못함");
	}

	@Test
	void 크기_상한을_넘는_파일은_실패한다() {
		web.replies(request -> Reply.image(new byte[(int) DataSize.ofMegabytes(1).toBytes() + 1]));

		assertThatThrownBy(() -> downloader.download(UrlImageDownloader.parse("http://images.example.com/big.jpg")))
			.isInstanceOf(UrlDownloadException.class)
			.hasMessageContaining("크기 상한");
	}

	@ParameterizedTest
	@ValueSource(strings = { "ftp://example.com/a.jpg", "file:///etc/passwd", "javascript:alert(1)", "//example.com/a.jpg",
			"example.com/a.jpg", "http:///a.jpg", "http://user:pw@example.com/a.jpg", "http://example.com@10.0.0.1/a.jpg",
			"http://example.com:8080/a.jpg", "https://example.com:80/a.jpg", "http://exa mple.com/a.jpg",
			"http://example.com\\@10.0.0.1/a.jpg", "http://한글.kr/a.jpg" })
	void 형식이_틀린_주소는_받지_않는다(String url) {
		assertThatThrownBy(() -> UrlImageDownloader.parse(url)).isInstanceOf(UrlDownloadException.class);
	}

	@Test
	void 주소는_2000자까지_받는다() {
		String prefix = "http://example.com/";

		assertThat(UrlImageDownloader.parse(prefix + "a".repeat(2000 - prefix.length())).getHost()).isEqualTo("example.com");
		assertThatThrownBy(() -> UrlImageDownloader.parse(prefix + "a".repeat(2001 - prefix.length())))
			.isInstanceOf(UrlDownloadException.class);
	}

	@Test
	void 주소는_한_번만_읽는다_앞뒤_공백은_떼고_한글_경로는_퍼센트로_바꾸고_포트는_기본값만() {
		assertThat(UrlImageDownloader.parse("  https://Example.com/사진.jpg?q=1#top \n").toString())
			.isEqualTo("https://Example.com/%EC%82%AC%EC%A7%84.jpg?q=1#top");
		assertThat(UrlImageDownloader.parse("http://example.com:80/a.jpg").getPort()).isEqualTo(80);
		assertThat(UrlImageDownloader.parse("HTTPS://example.com:443/a.jpg").getPort()).isEqualTo(443);
	}

	/**
	 * 여기부터는 바꿔 끼운 것 없이 운영의 이름 풀이를 그대로 쓴다(진짜 OutboundNetwork).
	 * 이 컴퓨터(루프백)를 가리키는 여러 표기가 모두 연결 전에 걸러지는지 본다. 연결을 시도했는지는 세어서 확인한다.
	 */
	static final class CountingNetwork extends OutboundNetwork {

		final List<String> connections = new CopyOnWriteArrayList<>();

		@Override
		public Socket connect(InetAddress address, int port, Duration timeout) throws IOException {
			connections.add(address.getHostAddress() + ":" + port);
			return super.connect(address, port, timeout);
		}

	}

	@ParameterizedTest
	@ValueSource(strings = { "http://localhost/admin", "http://127.0.0.1/admin", "http://[::1]/admin",
			"http://[::ffff:127.0.0.1]/admin", "http://[0:0:0:0:0:ffff:7f00:1]/admin", "http://0.0.0.0/admin",
			"http://[::]/admin", "http://127.0.0.1:80/admin", "https://127.0.0.1/admin", "http://169.254.169.254/latest/",
			"http://[fd00::1]/", "http://[::ffff:169.254.169.254]/latest/",
			// 10진수 하나로 쓴 127.0.0.1, 192.168.0.1, 0.0.0.0. 자바의 이름 풀이가 IP로 읽는다.
			"http://2130706433/admin", "http://3232235521/admin", "http://0/admin" })
	void 이_컴퓨터와_내부망을_가리키는_표기는_운영의_이름_풀이로도_BLOCKED_ADDRESS이고_연결을_시도하지_않는다(String url) {
		CountingNetwork real = new CountingNetwork();
		UrlImageDownloader realDownloader = new UrlImageDownloader(real, limits(Duration.ofSeconds(3), Duration.ofSeconds(1)));

		UrlDownloadException blocked = catchThrowableOfType(UrlDownloadException.class,
				() -> realDownloader.download(UrlImageDownloader.parse(url)));

		assertThat(blocked.blockedAddress()).isTrue();
		assertThat(real.connections).isEmpty();
	}

	// 브라우저는 이런 표기를 127.0.0.1로 읽는다. 자바는 16진수·8진수 표기를 IP로 읽지 않고(이름 풀이가 거절한다),
	// 점이 모자란 표기는 주소로 읽지 않는다(parse가 거절한다). 어느 쪽이든 연결까지 가지 않는다. DNS에도 묻지 않는다.
	@ParameterizedTest
	@ValueSource(strings = { "http://0x7f000001/admin", "http://017700000001/admin", "http://0x7f.0.0.1/admin",
			"http://127.1/admin", "http://127.0.0.1.:80/admin" })
	void 숫자를_다르게_쓴_루프백_표기는_차단이_아니어도_연결_전에_실패한다(String url) {
		CountingNetwork real = new CountingNetwork();
		UrlImageDownloader realDownloader = new UrlImageDownloader(real, limits(Duration.ofSeconds(3), Duration.ofSeconds(1)));

		assertThatThrownBy(() -> realDownloader.download(UrlImageDownloader.parse(url)))
			.isInstanceOf(UrlDownloadException.class);
		assertThat(real.connections).isEmpty();
	}

	// 같은 글자를 브라우저는 8진수로 읽어 127.0.0.1로, 자바는 10진수로 읽어 177.0.0.1로 본다.
	// 서버는 자기가 푼 IP(177.0.0.1)를 검사하고 그 IP에 연결한다. 읽는 법이 달라도 검사한 주소와 연결하는 주소가 갈리지 않는다.
	@Test
	void 읽는_쪽마다_값이_다른_표기는_서버가_푼_IP를_검사하고_그_IP에만_연결한다() throws Exception {
		assertThat(new OutboundNetwork().resolve("0177.0.0.1", Duration.ofSeconds(3)))
			.containsExactly(InetAddress.ofLiteral("177.0.0.1"));
		internet.serve("177.0.0.1", web.port());

		byte[] bytes = downloader.download(UrlImageDownloader.parse("http://0177.0.0.1/a.jpg"));

		assertThat(bytes).isEqualTo(IMAGE);
		assertThat(internet.connections()).containsExactly("177.0.0.1:80");
	}

	private static UrlImportProperties limits(Duration connectTimeout, Duration readTimeout) {
		return new UrlImportProperties(connectTimeout, readTimeout, DataSize.ofMegabytes(1), 3, 2, 10,
				Duration.ofSeconds(5));
	}

}
