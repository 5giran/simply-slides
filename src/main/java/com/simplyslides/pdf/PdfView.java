package com.simplyslides.pdf;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 응답에 나가는 PDF 작업 하나. 다운로드 주소는 READY일 때만, 실패 이유는 FAILED일 때만 있다. 값이 없는 칸은 JSON에 쓰지 않는다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PdfView(long id, PdfStatus status, @Nullable String failureReason, @Nullable String downloadUrl,
		@Nullable Instant downloadUrlExpiresAt) {

	static PdfView queued(long id) {
		return new PdfView(id, PdfStatus.QUEUED, null, null, null);
	}

}
