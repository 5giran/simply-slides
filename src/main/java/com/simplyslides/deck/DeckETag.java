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
