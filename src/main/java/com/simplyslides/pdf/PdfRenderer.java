package com.simplyslides.pdf;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

import com.simplyslides.deck.Deck;
import com.simplyslides.deck.DeckRepository;
import com.simplyslides.pdf.RenderTokens.Grant;

/**
 * PDF 작업 한 건을 만든다: RENDERING으로 바꾸기 → 렌더링 토큰 만들기 → Gotenberg 호출 → 파일 저장 → READY.
 * 트랜잭션으로 묶지 않는다. 렌더링이 도는 수 초~수십 초 동안 DB 커넥션을 잡고 있지 않으려고, DB에는 짧은 문장만 하나씩 보낸다.
 * 어떻게 끝나든 작업은 READY나 FAILED가 된다.
 */
@Component
class PdfRenderer {

	private static final Logger log = LoggerFactory.getLogger(PdfRenderer.class);

	private final PdfExportRepository exports;

	private final DeckRepository decks;

	private final RenderTokens renderTokens;

	private final GotenbergClient gotenberg;

	private final PdfStorage storage;

	private final String printUrl;

	PdfRenderer(PdfExportRepository exports, DeckRepository decks, RenderTokens renderTokens,
			GotenbergClient gotenberg, PdfStorage storage, PdfProperties properties) {
		this.exports = exports;
		this.decks = decks;
		this.renderTokens = renderTokens;
		this.gotenberg = gotenberg;
		this.storage = storage;
		this.printUrl = properties.appBaseUrl() + "/print";
	}

	/** 대기열의 처리 스레드가 부른다. */
	void run(long jobId) {
		// QUEUED일 때만 집는다. 0이면 덱이 지워져 작업도 사라진 것이다.
		if (exports.markRendering(jobId, Instant.now()) == 0) {
			return;
		}
		PdfExport job = exports.findById(jobId).orElse(null);
		Deck deck = job == null ? null : decks.findById(job.getDeckId()).orElse(null);
		if (deck == null) {
			return;
		}
		// 기다리는 동안 덱이 바뀌었으면 크롬을 띄우지 않고 끝낸다. 최종 판단은 인쇄용 조회가 한 번 더 한다
		// (이 확인과 크롬이 데이터를 읽는 순간 사이에도 덱이 바뀔 수 있다).
		if (deck.getVersion() != job.getDeckVersion()) {
			fail(jobId, PdfFailureReason.DECK_CHANGED);
			return;
		}
		// 토큰은 지금 만든다. 요청을 받을 때 만들면 대기열에서 기다리는 동안 유효 시간이 끝난다.
		String token;
		try {
			token = renderTokens.issue(new Grant(jobId, job.getDeckId(), job.getDeckVersion()));
		}
		catch (RuntimeException failed) {
			// Redis에 닿지 못하면 토큰을 만들 수 없다. 여기서 끝내지 않으면 작업이 RENDERING으로 남아 화면이 끝없이 기다린다.
			log.error("PDF 작업 {} 렌더링 토큰을 만들지 못함", jobId, failed);
			fail(jobId, PdfFailureReason.RENDER_FAILED);
			return;
		}
		try {
			// 토큰은 주소의 # 뒤에 둔다. # 뒤는 크롬이 서버로 보내지 않아서 접근 로그에 남지 않는다. 이 주소를 로그에 찍지 않는다.
			byte[] pdf = gotenberg.render(printUrl + "#" + token);
			// 토큰이 그대로 남아 있으면 인쇄 화면이 데이터를 읽지 않고 그려진 것이다(빈 화면).
			if (renderTokens.discard(token)) {
				throw new IllegalStateException("인쇄 화면이 데이터를 읽지 않았다");
			}
			if (!looksLikePdf(pdf)) {
				throw new IllegalStateException("Gotenberg의 응답이 PDF가 아니다");
			}
			String key = PdfStorage.key(job.getDeckId(), job.getDeckVersion());
			storage.put(key, pdf, deck.getTitle());
			exports.markReady(jobId, key, Instant.now());
		}
		catch (GotenbergClient.Timeout tooSlow) {
			log.warn("PDF 작업 {} 렌더링이 시간 상한을 넘어 중단", jobId);
			fail(jobId, PdfFailureReason.RENDER_TIMEOUT);
		}
		catch (RestClientResponseException rejected) {
			// Gotenberg가 이유를 본문에 적어 준다(어느 리소스가 몇 번 상태였는지, 어떤 예외였는지). 토큰은 가리고 남긴다.
			log.warn("PDF 작업 {} 렌더링 실패: Gotenberg {} {}", jobId, rejected.getStatusCode().value(),
					rejected.getResponseBodyAsString().replace(token, "***"));
			fail(jobId, PdfFailureReason.RENDER_FAILED);
		}
		catch (RuntimeException failed) {
			log.error("PDF 작업 {} 렌더링 실패", jobId, failed);
			fail(jobId, PdfFailureReason.RENDER_FAILED);
		}
		finally {
			renderTokens.discard(token);
		}
	}

	// 인쇄용 조회가 먼저 DECK_CHANGED로 끝낸 작업이면 0행이고, 먼저 적힌 이유가 남는다.
	private void fail(long jobId, PdfFailureReason reason) {
		exports.markFailed(jobId, reason.name(), Instant.now());
	}

	// PDF 파일은 "%PDF-"로 시작한다.
	private static boolean looksLikePdf(byte[] bytes) {
		return bytes != null && bytes.length > 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D'
				&& bytes[3] == 'F' && bytes[4] == '-';
	}

}
