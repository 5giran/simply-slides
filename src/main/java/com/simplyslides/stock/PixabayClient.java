package com.simplyslides.stock;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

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
 * 밖으로는 우리 타입(StockPhoto, StockOriginal)만 내보낸다. 제공자를 바꾸면 이 클래스를 바꾼다.
 *
 * 확인한 것(공식 문서 https://pixabay.com/api/docs/ 와 실제 응답, 2026-12-11):
 * - 성공은 JSON. 오류는 HTTP 상태와 글자 한 줄이다(JSON이 아니다). 예: 400 "[ERROR 400] Invalid API key. ..."
 * - 결과의 끝을 넘은 페이지도 400이다: [ERROR 400] "page" is out of valid range.
 * - 한도(API 키 하나에 60초 100회)를 넘으면 429이고, X-RateLimit-Reset 헤더가 한도가 다시 열릴 때까지 남은 초다.
 * - API 키는 쿼리 문자열로 보낸다. 그래서 요청 주소를 로그와 예외 메시지에 남기지 않는다.
 * - 사진 주소: previewURL은 cdn.pixabay.com(150px), webformatURL(640px)과 largeImageURL(1280px)은 pixabay.com/get/ 아래의
 *   서명이 든 임시 주소다. 문서에 webformatURL은 24시간 유효라고 적혀 있다. largeImageURL은 리다이렉트 없이 JPEG를 준다.
 */
@Component
public class PixabayClient {

	private static final Logger log = LoggerFactory.getLogger(PixabayClient.class);

	// 한 페이지의 사진 수(docs/spec.md). Pixabay의 기본값과 같지만 기본값에 기대지 않고 보낸다.
	static final int PER_PAGE = 20;

	// 결과의 끝을 넘은 페이지에 Pixabay가 주는 글자. 상태 코드(400)만으로는 틀린 키와 구분되지 않아서 글자를 본다.
	private static final String PAGE_OUT_OF_RANGE = "out of valid range";

	// 없는 사진 ID에 Pixabay가 주는 글자. 이것도 400이다.
	private static final String PHOTO_NOT_FOUND = "does not exist";

	private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);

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
			int webformatWidth, int webformatHeight, @Nullable String largeImageURL, @Nullable String user,
			@Nullable String userURL) {
	}

	/** 사진 하나에서 꺼낸 것: 화면에 내려 주는 것(photo)과 덱에 가져올 때 쓰는 것(original). */
	public record Found(StockPhoto photo, StockOriginal original) {
	}

	// 내려받은 결과. 리다이렉트면 bytes가 없고 redirectTo가 있다.
	private record Fetched(byte @Nullable [] bytes, @Nullable URI redirectTo) {
	}

	private final RestClient api;

	private final String apiKey;

	// 사진을 내려받는 클라이언트. API용과 따로 둔다(시간 상한이 다르다).
	private final RestClient images;

	private final StockProperties.Download downloadLimits;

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

		this.downloadLimits = properties.download();
		JdkClientHttpRequestFactory downloads = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(downloadLimits.connectTimeout())
			// 리다이렉트를 클라이언트가 알아서 따라가게 두지 않는다. 옮겨 가는 주소를 매번 우리가 검사해야 한다(download).
			.followRedirects(HttpClient.Redirect.NEVER)
			.build());
		downloads.setReadTimeout(downloadLimits.readTimeout());
		this.images = RestClient.builder().requestFactory(downloads).build();
	}

	/**
	 * 사진 검색. 조건은 고정이다: 사진만, 모든 연령용만, 한 페이지 20장.
	 * 결과가 없거나 결과의 끝을 넘은 페이지면 빈 목록이다(실패가 아니다).
	 *
	 * @throws StockUnavailableException 시간 초과, 오류 응답, 한도 초과, API 키 없음
	 */
	public List<Found> search(SearchQuery query) {
		requireApiKey();
		Response response = call("?key={key}&q={q}&lang={lang}&image_type=photo&safesearch=true&per_page={perPage}&page={page}",
				new Object[] { apiKey, query.text(), query.lang(), PER_PAGE, query.page() }, PAGE_OUT_OF_RANGE);
		if (response == null || response.hits() == null) {
			return List.of();
		}
		return response.hits().stream().filter(PixabayClient::usable).map(PixabayClient::toFound).toList();
	}

	/**
	 * 사진 ID로 그 사진의 주소와 작가 정보를 받는다. 없는 ID면 비어 있다.
	 * 없는 ID에 Pixabay는 404가 아니라 400과 글자 한 줄을 준다: [ERROR 400] Image #... does not exist.
	 *
	 * @throws StockUnavailableException 시간 초과, 오류 응답, 한도 초과, API 키 없음
	 */
	public Optional<Found> photo(long photoId) {
		requireApiKey();
		Response response = call("?key={key}&id={id}", new Object[] { apiKey, photoId }, PHOTO_NOT_FOUND);
		if (response == null || response.hits() == null) {
			return Optional.empty();
		}
		return response.hits().stream().filter(PixabayClient::usable).map(PixabayClient::toFound).findFirst();
	}

	/**
	 * Pixabay 이미지 서버에서 사진을 내려받는다. 주소는 Pixabay API가 준 것이지만 그대로 믿지 않는다.
	 * - https이고 호스트가 허용 목록과 정확히 같을 때만 연다(끝이 같은지로 보면 evilpixabay.com이 통과한다).
	 * - 리다이렉트는 직접 따라가며 옮겨 갈 주소마다 같은 검사를 한다. 정해진 횟수를 넘으면 그만둔다.
	 * - 크기는 받으면서 센다. 서버가 말한 Content-Length를 믿지 않는다.
	 *
	 * @throws StockDownloadException 허용하지 않는 주소, 시간 초과, 크기 초과, 2xx가 아닌 응답
	 */
	public byte[] download(String url) {
		URI current = requireAllowed(url, downloadLimits.allowedOrigins());
		for (int redirects = 0;; redirects++) {
			Fetched fetched = fetch(current);
			if (fetched.bytes() != null) {
				return fetched.bytes();
			}
			if (redirects == downloadLimits.maxRedirects()) {
				throw new StockDownloadException("리다이렉트가 " + downloadLimits.maxRedirects() + "번을 넘음", false);
			}
			// Location은 상대 주소일 수 있다. 지금 주소를 기준으로 푼 뒤에 검사한다.
			current = requireAllowed(current.resolve(fetched.redirectTo()).toString(), downloadLimits.allowedOrigins());
		}
	}

	private Fetched fetch(URI uri) {
		int maxBytes = Math.toIntExact(downloadLimits.maxSize().toBytes());
		try {
			return images.get().uri(uri).exchange((request, response) -> {
				int status = response.getStatusCode().value();
				URI location = response.getHeaders().getLocation();
				if (REDIRECTS.contains(status) && location != null) {
					return new Fetched(null, location);
				}
				if (status != 200) {
					throw new StockDownloadException("이미지 서버가 HTTP " + status, status >= 400 && status < 500);
				}
				// 상한보다 1바이트 더 읽어 본다. 더 읽히면 상한을 넘은 파일이다. 나머지는 받지 않고 연결을 닫는다.
				byte[] bytes = response.getBody().readNBytes(maxBytes + 1);
				if (bytes.length > maxBytes) {
					throw new StockDownloadException("크기 상한(" + downloadLimits.maxSize().toMegabytes() + "MB) 초과", false);
				}
				return new Fetched(bytes, null);
			});
		}
		catch (StockDownloadException failed) {
			throw failed;
		}
		catch (RestClientException failed) {
			Throwable cause = NestedExceptionUtils.getMostSpecificCause(failed);
			throw new StockDownloadException(cause instanceof HttpTimeoutException ? "시간 초과"
					: "내려받기 실패(" + cause.getClass().getSimpleName() + ")", false);
		}
	}

	/** 내려받아도 되는 주소인지 본다. 통과한 주소만 돌려준다. */
	static URI requireAllowed(String url, Set<String> allowedOrigins) {
		URI uri;
		try {
			uri = new URI(url);
		}
		catch (URISyntaxException malformed) {
			throw new StockDownloadException("주소를 읽지 못함", false);
		}
		// user@host 꼴은 받지 않는다. https://pixabay.com@evil.example 의 호스트는 evil.example이다.
		if (uri.getScheme() == null || uri.getHost() == null || uri.getUserInfo() != null
				|| !allowedOrigins.contains(origin(uri))) {
			throw new StockDownloadException("허용하지 않는 주소(" + uri.getScheme() + "://" + uri.getHost() + ")", false);
		}
		return uri;
	}

	// scheme://host[:port]. 포트를 적은 주소는 포트까지 같아야 한다.
	private static String origin(URI uri) {
		String origin = uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT);
		return uri.getPort() == -1 ? origin : origin + ":" + uri.getPort();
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

	// 보여 주거나 가져올 수 없는 사진(주소가 없음)은 뺀다.
	private static boolean usable(Hit hit) {
		return hit.previewURL() != null && hit.webformatURL() != null && hit.largeImageURL() != null;
	}

	private static Found toFound(Hit hit) {
		String authorName = authorName(hit.user());
		String authorUrl = pixabayLink(hit.userURL());
		String sourceUrl = pixabayLink(hit.pageURL());
		return new Found(
				new StockPhoto(hit.id(), hit.previewURL(), hit.webformatURL(), hit.webformatWidth(),
						hit.webformatHeight(), authorName, authorUrl, sourceUrl),
				new StockOriginal(hit.largeImageURL(), authorName, authorUrl, sourceUrl));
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
