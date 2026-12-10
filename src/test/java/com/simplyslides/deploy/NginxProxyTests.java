package com.simplyslides.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

import com.simplyslides.TestcontainersConfiguration;

/**
 * 운영 nginx 설정(deploy/nginx)을 실제 nginx 컨테이너로 띄우고, 운영 프로필(prod)로 뜬 앱 앞에 세워 확인한다.
 * 요청 경로: 테스트 → nginx(컨테이너, 80) → 앱(호스트, 무작위 포트).
 * 운영과 다른 점은 서버 블록(TLS 없음)뿐이다. http 설정, 경로 규칙, IP 복원 설정은 운영 파일 그대로다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"management.server.port=0",
		// 테스트에서는 nginx가 Testcontainers의 터널을 거쳐 127.0.0.1에서 들어온다. 운영은 nginx 고정 IP다.
		"server.tomcat.remoteip.internal-proxies=127\\.0\\.0\\.1" })
@ActiveProfiles("prod")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NginxProxyTests {

	private static final String FORGED_IP = "203.0.113.7";

	private static final String CONF_DIR = "/etc/nginx/simply-slides/";

	@LocalServerPort
	int appPort;

	@LocalManagementPort
	int managementPort;

	private GenericContainer<?> nginx;

	private final HttpClient http = HttpClient.newHttpClient();

	@BeforeAll
	void startNginx() {
		// 컨테이너 안의 host.testcontainers.internal:{포트}가 호스트의 앱으로 이어진다.
		Testcontainers.exposeHostPorts(appPort, managementPort);
		nginx = new GenericContainer<>(DockerImageName.parse("nginx:1.30-alpine"))
			.withCopyFileToContainer(MountableFile.forHostPath("deploy/nginx/nginx.conf"), CONF_DIR + "nginx.conf")
			.withCopyFileToContainer(MountableFile.forHostPath("deploy/nginx/cloudflare-ips.conf"), CONF_DIR + "cloudflare-ips.conf")
			.withCopyFileToContainer(MountableFile.forHostPath("deploy/nginx/app-locations.conf"), CONF_DIR + "app-locations.conf")
			.withCopyFileToContainer(MountableFile.forHostPath("deploy/nginx/app-proxy-headers.conf"), CONF_DIR + "app-proxy-headers.conf")
			// 운영의 sites/slides.conf 대신 넣는 서버 블록. 운영과 다른 점은 TLS가 없고 upstream이 호스트의 앱이라는 것뿐이다.
			.withCopyToContainer(Transferable.of("""
					upstream app_backend { server host.testcontainers.internal:%d; }
					upstream app_management { server host.testcontainers.internal:%d; }
					server {
					    listen 80;
					    include /etc/nginx/simply-slides/app-locations.conf;
					}
					""".formatted(appPort, managementPort)), CONF_DIR + "sites/test.conf")
			.withCommand("nginx", "-c", CONF_DIR + "nginx.conf", "-g", "daemon off;")
			.withExposedPorts(80)
			.waitingFor(Wait.forListeningPort());
		nginx.start();
	}

	@AfterAll
	void stopNginx() {
		nginx.stop();
	}

	@Test
	void health는_nginx를_거쳐_200이다() throws Exception {
		HttpResponse<String> response = viaNginx("/actuator/health");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"UP\"");
	}

	@Test
	void metrics는_앱_안에서는_열려_있지만_nginx를_거치면_404다() throws Exception {
		// 앱은 metrics를 연다(운영에서 서버 안에서 보려고). 막는 것은 nginx라는 것을 먼저 확인한다.
		assertThat(send(URI.create("http://localhost:" + managementPort + "/actuator/metrics")).statusCode()).isEqualTo(200);

		assertThat(viaNginx("/actuator/metrics").statusCode()).isEqualTo(404);
		assertThat(viaNginx("/actuator").statusCode()).isEqualTo(404);
	}

	@Test
	void 경로를_꼬아도_metrics에_닿지_않는다() throws Exception {
		for (String path : new String[] { "/actuator/health/../metrics", "/actuator/health/%2e%2e/metrics",
				"/x/..;/actuator/metrics", "/actuator/health;/metrics", "/actuator/metrics/" }) {
			assertThat(viaNginx(path).statusCode()).as(path).isNotEqualTo(200);
		}
	}

	@Test
	void 앱의_일반_포트에는_actuator가_없다() throws Exception {
		HttpResponse<String> response = send(URI.create("http://localhost:" + appPort + "/actuator/metrics"));

		assertThat(response.statusCode()).isEqualTo(404);
	}

	@Test
	void PDF_인쇄용_화면과_인쇄용_조회는_앱에는_있지만_nginx를_거치면_404다() throws Exception {
		// PDF를 만드는 크롬은 내부망에서 앱으로 바로 온다. 그 경로는 열려 있어야 한다.
		assertThat(send(URI.create("http://localhost:" + appPort + "/print")).statusCode()).isEqualTo(200);
		assertThat(send(URI.create("http://localhost:" + appPort + "/api/print")).statusCode()).isEqualTo(401);

		for (String path : new String[] { "/print", "/print.html", "/api/print", "//print", "/print%2ehtml" }) {
			assertThat(viaNginx(path).statusCode()).as(path).isEqualTo(404);
		}
		// 인쇄 화면이 쓰는 파일(CSS, JS)은 다른 화면도 쓰는 정적 파일이라 그대로 나간다.
		assertThat(viaNginx("/css/slide.css").statusCode()).isEqualTo(200);
	}

	@Test
	void Cloudflare가_아닌_곳에서_보낸_CF_Connecting_IP와_X_Forwarded_For는_쓰지_않는다() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(nginxUri("/test/client-ip"))
			.header("CF-Connecting-IP", FORGED_IP)
			.header("X-Forwarded-For", FORGED_IP)
			.build();

		String clientIp = http.send(request, HttpResponse.BodyHandlers.ofString()).body();

		// 앱이 본 IP는 nginx가 본 접속 주소(도커 게이트웨이)다. 위조한 값도, 터널 주소(127.0.0.1)도 아니다.
		assertThat(clientIp).isNotBlank().isNotEqualTo(FORGED_IP).isNotEqualTo("127.0.0.1");
	}

	@Test
	void 요청_본문이_1MB를_넘으면_nginx가_413으로_막는다() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(nginxUri("/api/decks"))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofByteArray(new byte[1024 * 1024 + 1]))
			.build();

		assertThat(http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(413);
	}

	@Test
	void 응답에_nginx_버전이_없다() throws Exception {
		HttpResponse<String> response = viaNginx("/actuator/metrics");

		assertThat(response.headers().firstValue("Server")).hasValue("nginx");
		assertThat(response.body()).doesNotContainPattern("nginx/\\d");
	}

	private HttpResponse<String> viaNginx(String path) throws Exception {
		return send(nginxUri(path));
	}

	private URI nginxUri(String path) {
		return URI.create("http://" + nginx.getHost() + ":" + nginx.getMappedPort(80) + path);
	}

	private HttpResponse<String> send(URI uri) throws Exception {
		return http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
	}

}
