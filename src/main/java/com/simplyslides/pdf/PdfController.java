package com.simplyslides.pdf;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.deck.Deck;
import com.simplyslides.deck.SharedDeckView;
import com.simplyslides.ratelimit.RateLimitTarget;
import com.simplyslides.ratelimit.RateLimited;

/**
 * PDF API. 렌더링은 비동기라서, 화면은 요청 뒤에 작업 하나의 상태를 주기적으로 조회한다(이미지 처리와 같다).
 * 인쇄용 조회(/api/print)는 편집 API가 아니다. 편집 토큰이 아니라 렌더링 토큰으로 읽고, PDF를 만드는 크롬만 부른다.
 */
@RestController
class PdfController {

	private static final String BEARER = "Bearer ";

	private final PdfService pdfService;

	PdfController(PdfService pdfService) {
		this.pdfService = pdfService;
	}

	// 202: 작업을 받았다(또는 이미 만들고 있다). 200: 이 버전의 PDF가 이미 있다.
	@RateLimited(RateLimitTarget.PDF)
	@PostMapping("/api/deck/pdf")
	ResponseEntity<PdfView> request(@AuthenticationPrincipal Deck deck) {
		PdfView job = pdfService.request(deck);
		return ResponseEntity.status(job.status() == PdfStatus.READY ? HttpStatus.OK : HttpStatus.ACCEPTED).body(job);
	}

	@GetMapping("/api/deck/pdf/{jobId}")
	PdfView get(@AuthenticationPrincipal Deck deck, @PathVariable long jobId) {
		return pdfService.get(deck.getId(), jobId);
	}

	// 토큰은 헤더에서만 읽고 로그에 남기지 않는다.
	@GetMapping("/api/print")
	SharedDeckView print(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
		if (authorization == null || !authorization.startsWith(BEARER)) {
			throw new ApiException(ErrorCode.INVALID_TOKEN, "렌더링 토큰이 없거나 이미 쓰였습니다.");
		}
		return pdfService.print(authorization.substring(BEARER.length()).trim());
	}

}
