package com.simplyslides.common.config;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Content-Security-Policy 헤더의 값을 만든다. 브라우저에게 "이 화면이 불러도 되는 것"을 알려 주는 허용 목록이다.
 * 편집 토큰이 브라우저에 있어서 스크립트가 하나라도 끼어들면 곧 권한 탈취다(docs/spec.md "XSS 방어").
 * 첫 방어는 글자를 텍스트로만 넣는 것이고(화면 코드), 이 헤더는 그 방어가 뚫렸을 때의 두 번째 방어다.
 * 화면이 실제로 쓰는 것만 연다. 우리 서버 밖의 주소는 이미지 주소, 소재 미리보기 주소, 업로드 주소뿐이고 설정에서 읽는다.
 */
final class ContentSecurityPolicy {

	private ContentSecurityPolicy() {
	}

	/**
	 * @param imageBaseUrls 화면이 이미지를 받는 주소들(공개 이미지 주소, PDF 인쇄 화면용 주소)
	 * @param stockPreviewOrigins 무료 소재 검색 결과의 미리보기가 오는 곳(Pixabay). 고른 사진은 우리 저장소에서 온다
	 * @param uploadEndpoint 브라우저가 파일을 올리는 저장소 주소(presigned PUT)
	 * @param printImageBaseUrl PDF 인쇄 화면이 이미지를 받는 주소. 인쇄 화면은 사진을 fetch로 읽어 JPEG으로 바꾼다(js/print-photos.js)
	 */
	static String build(Collection<String> imageBaseUrls, Collection<String> stockPreviewOrigins, URI uploadEndpoint,
			String printImageBaseUrl) {
		Set<String> fetchOrigins = new LinkedHashSet<>();
		fetchOrigins.add(origin(uploadEndpoint));
		fetchOrigins.add(origin(URI.create(printImageBaseUrl)));
		Set<String> imageOrigins = new LinkedHashSet<>();
		imageBaseUrls.forEach(url -> imageOrigins.add(origin(URI.create(url))));
		stockPreviewOrigins.forEach(url -> imageOrigins.add(origin(URI.create(url))));
		return String.join("; ",
				// 따로 정하지 않은 종류는 우리 서버에서 온 것만.
				"default-src 'self'",
				// 스크립트는 우리 서버의 파일만. HTML 안에 적힌 스크립트(인라인)와 eval은 막힌다.
				"script-src 'self'",
				// 스타일도 파일만. style 속성은 막힌다(요소마다 다른 값은 CSS 변수로 넣는다. dom.js).
				"style-src 'self'",
				// 이미지: 우리 서버(아이콘), 저장소의 공개 주소, 올리기 전에 기기의 사진을 읽어 줄일 때 쓰는 blob: 주소,
				// 무료 소재 검색 결과의 미리보기(Pixabay). 미리보기만 Pixabay에서 바로 받고, fetch(connect-src)는 열지 않는다.
				"img-src 'self' blob: " + String.join(" ", imageOrigins),
				"font-src 'self'",
				// fetch로 부를 수 있는 곳: 우리 API, 사진을 올리는 저장소, PDF 인쇄 화면이 사진을 읽는 이미지 주소.
				// 이미지 주소는 img-src에 이미 열려 있다. fetch로 읽은 내용을 스크립트가 볼 수 있는지는 그 주소의 CORS가 따로 정한다.
				"connect-src 'self' " + String.join(" ", fetchOrigins),
				// 플러그인, <base> 바꿔치기, 다른 사이트의 틀(iframe) 안에 넣기, 다른 곳으로 보내는 폼을 막는다.
				"object-src 'none'", "base-uri 'none'", "frame-ancestors 'none'", "form-action 'self'");
	}

	// 주소에서 경로를 뺀 부분(scheme://host[:port]). CSP는 출처 단위로 적는다.
	private static String origin(URI uri) {
		return uri.getScheme() + "://" + uri.getAuthority();
	}

}
