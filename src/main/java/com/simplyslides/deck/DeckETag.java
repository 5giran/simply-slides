package com.simplyslides.deck;

import org.jspecify.annotations.Nullable;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

/**
 * 덱 버전 ↔ HTTP 헤더. 편집 조회는 ETag: "{버전}"을 내려 주고, 수정 요청은 그 값을 If-Match로 되돌려 보낸다.
 */
public final class DeckETag {

	private DeckETag() {
	}

	public static String of(long version) {
		return "\"" + version + "\"";
	}

	/** If-Match 헤더에서 덱 버전을 읽는다. 없으면 428, 우리가 준 값이 아니면(숫자가 아니면) 맞을 수 없으므로 412. */
	public static long requireIfMatch(@Nullable String ifMatch) {
		if (ifMatch == null || ifMatch.isBlank()) {
			throw new ApiException(ErrorCode.PRECONDITION_REQUIRED, "If-Match 헤더에 덱 버전을 보내야 합니다.");
		}
		String value = ifMatch.trim();
		// 약한 표시(W/)는 떼고 읽는다. CDN(Cloudflare)은 응답을 압축하면서 ETag "3"을 W/"3"으로 바꾸고,
		// 브라우저는 받은 값을 그대로 돌려보낸다. 이 값은 내용 비교용이 아니라 우리가 준 버전 번호라서 숫자만 같으면 된다.
		if (value.startsWith("W/")) {
			value = value.substring(2);
		}
		if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
			value = value.substring(1, value.length() - 1);
		}
		try {
			return Long.parseLong(value);
		}
		catch (NumberFormatException e) {
			throw new ApiException(ErrorCode.VERSION_CONFLICT, "덱이 다른 곳에서 수정되었습니다. 다시 불러온 뒤 시도하세요.");
		}
	}

}
