package com.simplyslides.pdf;

import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Gotenberg(헤드리스 크롬 컨테이너)에 "이 주소를 열어 PDF로 만들어 달라"고 요청한다.
 * 요청 형식은 Gotenberg 9의 POST /forms/chromium/convert/url (multipart 폼)이다.
 * 여기서 정하는 것: 쪽 크기, 화면이 준비될 때까지 기다리는 방법, 무엇을 실패로 볼지, 시간 상한.
 */
@Component
class GotenbergClient {

	/** 렌더링이 시간 상한 안에 끝나지 않았다. */
	static class Timeout extends RuntimeException {

		Timeout(Throwable cause) {
			super("Gotenberg가 시간 상한 안에 응답하지 않았다", cause);
		}

	}

	// 한 쪽의 크기(16:9). css/print.css의 @page 크기와 같아야 한다. 96px = 1인치라서 PDF에서는 13.33 x 7.5인치다.
	static final String PAGE_WIDTH = "1280px";

	static final String PAGE_HEIGHT = "720px";

	// 인쇄 화면(js/print.js)이 준비가 끝나면 'ready', 실패하면 'failed'를 넣는다. 어느 쪽이든 정해질 때까지 크롬이 기다린다.
	static final String WAIT_FOR = "window.printStatus !== undefined";

	// Gotenberg는 같은 내부망에 있다. 연결이 이만큼 안에 안 되면 떠 있지 않은 것이다.
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

	private final RestClient http;

	GotenbergClient(PdfProperties properties) {
		JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(CONNECT_TIMEOUT)
			.build());
		// 요청을 보낸 뒤 응답을 기다리는 시간의 상한. Gotenberg는 PDF를 다 만든 뒤에 응답하므로 이것이 곧 렌더링 시간 상한이다.
		requests.setReadTimeout(properties.renderTimeout());
		this.http = RestClient.builder().baseUrl(properties.gotenbergUrl().toString()).requestFactory(requests).build();
	}

	/**
	 * pageUrl을 크롬으로 열어 만든 PDF.
	 *
	 * @throws Timeout 시간 상한을 넘음
	 * @throws org.springframework.web.client.RestClientException 그 밖의 실패(Gotenberg가 4xx·5xx로 답함, 연결 실패)
	 */
	byte[] render(String pageUrl) {
		MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
		form.add("url", pageUrl);
		// 쪽 크기는 인쇄 화면의 CSS(@page)를 따르게 하고, 같은 값을 여기서도 준다(CSS를 못 읽었을 때의 기본값). 여백은 없다.
		form.add("preferCssPageSize", "true");
		form.add("paperWidth", PAGE_WIDTH);
		form.add("paperHeight", PAGE_HEIGHT);
		form.add("marginTop", "0");
		form.add("marginBottom", "0");
		form.add("marginLeft", "0");
		form.add("marginRight", "0");
		// 형광펜과 대표 색은 배경색이다. 기본값(false)이면 PDF에서 빠진다.
		form.add("printBackground", "true");
		form.add("waitForExpression", WAIT_FOR);
		// 아래 셋이 없으면 크롬은 데이터나 이미지를 못 받아도 "빈 화면의 PDF"를 200으로 돌려준다. 있으면 409다.
		// - 인쇄용 조회나 이미지가 4xx·5xx로 답함 (499 = 400~499, 599 = 500~599)
		// - 리소스를 아예 받지 못함(연결 거부, 허용 목록 밖의 주소)
		// - 인쇄 화면이 예외를 던짐(js/print.js가 준비에 실패하면 던진다)
		form.add("failOnResourceHttpStatusCodes", "[499,599]");
		form.add("failOnResourceLoadingFailed", "true");
		form.add("failOnConsoleExceptions", "true");
		try {
			return http.post()
				.uri("/forms/chromium/convert/url")
				.contentType(MediaType.MULTIPART_FORM_DATA)
				.body(form)
				.retrieve()
				.body(byte[].class);
		}
		catch (ResourceAccessException failed) {
			Throwable cause = NestedExceptionUtils.getMostSpecificCause(failed);
			if (cause instanceof HttpTimeoutException && !(cause instanceof HttpConnectTimeoutException)) {
				throw new Timeout(failed);
			}
			throw failed;
		}
	}

}
