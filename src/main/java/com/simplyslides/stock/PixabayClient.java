package com.simplyslides.stock;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Pixabay를 부르는 유일한 곳. Pixabay의 주소, 요청 형식, 응답의 칸 이름, 오류 형식은 이 클래스만 안다.
 * 밖으로는 우리 타입(StockPhoto)만 내보낸다. 제공자를 바꾸면 이 클래스를 바꾼다.
 *
 * 확인한 것(공식 문서 https://pixabay.com/api/docs/ 와 실제 응답, 2026-12-11):
 * - 성공은 JSON. 오류는 HTTP 상태와 글자 한 줄이다(JSON이 아니다). 예: 400 "[ERROR 400] Invalid API key. ..."
 * - 결과의 끝을 넘은 페이지도 400이다: [ERROR 400] "page" is out of valid range.
 * - 한도(API 키 하나에 60초 100회)를 넘으면 429이고, X-RateLimit-Reset 헤더가 한도가 다시 열릴 때까지 남은 초다.
 * - API 키는 쿼리 문자열로 보낸다. 그래서 요청 주소를 로그와 예외 메시지에 남기지 않는다.
 */
@Component
public class PixabayClient {

	private static final Logger log = LoggerFactory.getLogger(PixabayClient.class);

	// 한 페이지의 사진 수(docs/spec.md). Pixabay의 기본값과 같지만 기본값에 기대지 않고 보낸다.
	static final int PER_PAGE = 20;

	// 결과의 끝을 넘은 페이지에 Pixabay가 주는 글자. 상태 코드(400)만으로는 틀린 키와 구분되지 않아서 글자를 본다.
	private static final String PAGE_OUT_OF_RANGE = "out of valid range";

	// Pixabay가 호출 수를 세는 구간의 길이(문서: API 키 하나에 60초 100회).
	private static final Duration RATE_LIMIT_WINDOW = Duration.ofSeconds(60);

	// 작가 링크와 사진 페이지 링크는 이 주소로 시작할 때만 내보낸다. 화면이 이 값을 링크(href)로 쓴다.
	private static final String PIXABAY_SITE = "https://pixabay.com/";

	// deck_image.author_name의 길이. 넘는 이름은 잘라서 저장이 실패하지 않게 한다.
	private static final int MAX_AUTHOR_NAME_LENGTH = 200;

	// deck_image.author_url, source_url의 길이.
	private static final int MAX_LINK_LENGTH = 500;

	/** Pixabay 응답에서 우리가 읽는 칸만 적는다. 나머지 칸은 버린다. */
	@JsonIgnoreProperties(ignoreUnknown = true)
	record Response(@Nullable List<Hit> hits) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Hit(long id, @Nullable String pageURL, @Nullable String previewURL, @Nullable String webformatURL,
			int webformatWidth, int webformatHeight, @Nullable String user, @Nullable String userURL) {
	}

	private final RestClient api;

	private final String apiKey;

	PixabayClient(StockProperties properties) {
		this.apiKey = properties.apiKey() == null ? "" : properties.apiKey().strip();
		if (apiKey.isEmpty()) {
			log.warn("Pixabay API 키가 없다. 무료 소재 검색과 가져오기는 '지금 할 수 없음'으로 답한다");
		}
		JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(properties.timeout())
			// 리다이렉트를 따라가지 않는다. API는 리다이렉트하지 않고, 따라가면 API 키가 든 주소가 다른 곳으로 갈 수 있다.
			.followRedirects(HttpClient.Redirect.NEVER)
			.build());
		// 요청을 보낸 때부터 응답 본문을 다 읽을 때까지의 상한이다(연결 시간 포함).
		requests.setReadTimeout(properties.timeout());
		this.api = RestClient.builder().baseUrl(properties.apiUrl().toString()).requestFactory(requests).build();
	}

	/**
	 * 사진 검색. 조건은 고정이다: 사진만, 모든 연령용만, 한 페이지 20장.
	 * 결과가 없거나 결과의 끝을 넘은 페이지면 빈 목록이다(실패가 아니다).
	 *
	 * @throws StockUnavailableException 시간 초과, 오류 응답, 한도 초과, API 키 없음
	 */
	public List<StockPhoto> search(SearchQuery query) {
		requireApiKey();
		Response response = call("?key={key}&q={q}&lang={lang}&image_type=photo&safesearch=true&per_page={perPage}&page={page}",
				new Object[] { apiKey, query.text(), query.lang(), PER_PAGE, query.page() }, PAGE_OUT_OF_RANGE);
		if (response == null || response.hits() == null) {
			return List.of();
		}
		return response.hits().stream().filter(PixabayClient::usable).map(PixabayClient::toStockPhoto).toList();
	}

	private void requireApiKey() {
		if (apiKey.isEmpty()) {
			throw new StockUnavailableException("API 키가 설정되지 않음");
		}
	}

	/**
	 * GET 한 번. 200이면 JSON을 읽어 돌려준다. 400이고 본문에 emptyMarker가 있으면 null("없음")이다.
	 * 그 밖의 모든 경우는 StockUnavailableException이다.
	 * 값은 주소 틀의 {변수}로 넣는다. 변수로 넣은 값은 통째로 인코딩되어서, 검색어에 &나 =가 있어도 다른 파라미터가 되지 않는다.
	 */
	private @Nullable Response call(String uriTemplate, Object[] values, String emptyMarker) {
		try {
			return api.get().uri(uriTemplate, values).exchange((request, response) -> read(response, emptyMarker));
		}
		catch (StockUnavailableException unavailable) {
			throw unavailable;
		}
		catch (ResourceAccessException failed) {
			// 예외 메시지에는 요청 주소가 들어 있어서 옮기지 않는다. 종류만 남긴다.
			Throwable cause = NestedExceptionUtils.getMostSpecificCause(failed);
			throw new StockUnavailableException(cause instanceof HttpTimeoutException ? "시간 초과"
					: "연결 실패(" + cause.getClass().getSimpleName() + ")");
		}
		catch (RestClientException unreadable) {
			// 200인데 본문이 우리가 아는 JSON이 아니다.
			throw new StockUnavailableException("응답을 읽지 못함(" + unreadable.getClass().getSimpleName() + ")");
		}
	}

	private static @Nullable Response read(ConvertibleClientHttpResponse response, String emptyMarker)
			throws IOException {
		int status = response.getStatusCode().value();
		if (status == 200) {
			return response.bodyTo(Response.class);
		}
		if (status == 429) {
			throw new StockUnavailableException("HTTP 429", resetAfter(response.getHeaders()));
		}
		if (status == 400 && errorText(response).contains(emptyMarker)) {
			return null;
		}
		throw new StockUnavailableException("HTTP " + status);
	}

	// 오류 본문은 글자 한 줄이다. 앞부분만 읽는다.
	private static String errorText(ClientHttpResponse response) throws IOException {
		return new String(response.getBody().readNBytes(500), StandardCharsets.UTF_8);
	}

	// X-RateLimit-Reset: 한도가 다시 열릴 때까지 남은 초. 없거나 숫자가 아니면 한도 구간 전체(60초)로 본다.
	private static Duration resetAfter(HttpHeaders headers) {
		String seconds = headers.getFirst("X-RateLimit-Reset");
		try {
			return seconds == null ? RATE_LIMIT_WINDOW : Duration.ofSeconds(Long.parseLong(seconds.strip()));
		}
		catch (NumberFormatException notANumber) {
			return RATE_LIMIT_WINDOW;
		}
	}

	// 화면이 보여 줄 수 없는 사진(주소가 없음)은 뺀다.
	private static boolean usable(Hit hit) {
		return hit.previewURL() != null && hit.webformatURL() != null;
	}

	private static StockPhoto toStockPhoto(Hit hit) {
		return new StockPhoto(hit.id(), hit.previewURL(), hit.webformatURL(), hit.webformatWidth(),
				hit.webformatHeight(), authorName(hit.user()), pixabayLink(hit.userURL()), pixabayLink(hit.pageURL()));
	}

	private static String authorName(@Nullable String user) {
		if (user == null) {
			return "";
		}
		return user.length() <= MAX_AUTHOR_NAME_LENGTH ? user : user.substring(0, MAX_AUTHOR_NAME_LENGTH);
	}

	private static @Nullable String pixabayLink(@Nullable String url) {
		return url != null && url.startsWith(PIXABAY_SITE) && url.length() <= MAX_LINK_LENGTH ? url : null;
	}

}
