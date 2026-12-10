package com.simplyslides.pdf;

import java.time.Instant;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.deck.Deck;
import com.simplyslides.deck.DeckReader;
import com.simplyslides.deck.SharedDeckView;
import com.simplyslides.image.DeckImageRepository;
import com.simplyslides.image.ImageStatus;
import com.simplyslides.pdf.PdfStorage.DownloadUrl;
import com.simplyslides.pdf.RenderTokens.Grant;

/**
 * PDF 요청, 상태 조회, 인쇄용 조회.
 * "이 덱의 이 버전"의 PDF는 한 번만 만든다. 작업 행이 곧 캐시다(유니크 키 deck_id + deck_version).
 */
@Service
public class PdfService {

	private final PdfExportRepository exports;

	private final DeckImageRepository deckImages;

	private final PdfQueue queue;

	private final PdfStorage storage;

	private final RenderTokens renderTokens;

	private final DeckReader deckReader;

	private final PdfProperties properties;

	PdfService(PdfExportRepository exports, DeckImageRepository deckImages, PdfQueue queue, PdfStorage storage,
			RenderTokens renderTokens, DeckReader deckReader, PdfProperties properties) {
		this.exports = exports;
		this.deckImages = deckImages;
		this.queue = queue;
		this.storage = storage;
		this.renderTokens = renderTokens;
		this.deckReader = deckReader;
		this.properties = properties;
	}

	/**
	 * 지금 덱 버전의 PDF를 요청한다. 버전은 이 요청의 인증 필터가 읽은 덱의 버전이다.
	 * - 이 버전의 작업이 READY면 렌더링 없이 다운로드 주소를 준다.
	 * - QUEUED·RENDERING이면 그 작업을 돌려준다(작업을 또 만들지 않는다).
	 * - 없으면 만들고, FAILED면 같은 행을 되돌려서 대기열에 넣는다.
	 * 트랜잭션으로 묶지 않는다. 문장마다 바로 커밋되어야 처리 스레드와 동시에 온 다른 요청이 이 작업을 본다.
	 */
	public PdfView request(Deck deck) {
		long deckId = deck.getId();
		long version = deck.getVersion();
		PdfExport job = exports.findByDeckIdAndDeckVersion(deckId, version).orElse(null);
		if (job != null && job.getStatus() == PdfStatus.READY) {
			return view(job);
		}
		// 처리 중인 이미지는 PDF에 빈칸으로 들어간다. 그 PDF가 이 버전의 PDF로 남으면 안 된다.
		if (deckImages.existsByDeckIdAndStatus(deckId, ImageStatus.PROCESSING)) {
			throw new ApiException(ErrorCode.IMAGES_PROCESSING, "처리 중인 이미지가 있습니다. 처리가 끝난 뒤 다시 시도해 주세요.");
		}

		// 이 요청이 작업을 대기열에 넣을 차례인가. 같은 버전의 요청이 동시에 여럿 와도 true가 되는 요청은 하나뿐이다.
		boolean mine = false;
		if (job == null) {
			try {
				job = exports.saveAndFlush(PdfExport.queued(deckId, version, Instant.now()));
				mine = true;
			}
			catch (DataIntegrityViolationException createdByAnother) {
				// 동시에 온 다른 요청이 먼저 만들었다(유니크 키). 그 작업을 돌려받는다.
				job = exports.findByDeckIdAndDeckVersion(deckId, version).orElseThrow(() -> createdByAnother);
			}
		}
		else if (job.getStatus() == PdfStatus.FAILED) {
			mine = exports.requeue(job.getId(), Instant.now()) == 1;
			if (!mine) {
				// 다른 요청이 먼저 되돌렸다. 지금은 QUEUED이거나 그 뒤의 상태다.
				job = exports.findById(job.getId()).orElse(job);
			}
		}
		if (!mine) {
			return view(job);
		}
		if (!queue.submit(job.getId())) {
			// 받지 못한 작업을 QUEUED로 남기면 화면이 끝없이 기다린다. FAILED로 끝내 두면 다음 요청이 같은 행을 다시 쓴다.
			exports.markFailed(job.getId(), PdfFailureReason.QUEUE_FULL.name(), Instant.now());
			throw new ApiException(ErrorCode.QUEUE_FULL, "PDF 만들기가 밀려 있습니다. 잠시 뒤 다시 시도해 주세요.",
					properties.retryAfter());
		}
		return PdfView.queued(job.getId());
	}

	public PdfView get(long deckId, long jobId) {
		return exports.findByIdAndDeckId(jobId, deckId)
			.map(this::view)
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "PDF 작업을 찾을 수 없습니다."));
	}

	/**
	 * 인쇄용 조회. 렌더링 토큰을 쓰고(한 번뿐), 토큰에 묶인 버전의 덱만 내준다.
	 * 덱이 그 사이 바뀌었으면 내용을 주지 않고 그 작업을 FAILED로 끝낸다. 내주면 "버전 N의 PDF"에 버전 N+1의 내용이 들어간다.
	 */
	public SharedDeckView print(String renderToken) {
		Grant grant = renderTokens.consume(renderToken)
			.orElseThrow(() -> new ApiException(ErrorCode.INVALID_TOKEN, "렌더링 토큰이 없거나 이미 쓰였습니다."));
		return deckReader
			.readForPrint(grant.deckId(), grant.deckVersion(), properties.imageBaseUrl(), properties.imageWidth())
			.orElseThrow(() -> {
				exports.markFailed(grant.jobId(), PdfFailureReason.DECK_CHANGED.name(), Instant.now());
				return new ApiException(ErrorCode.VERSION_CONFLICT, "PDF 작업이 만들어진 뒤 덱이 바뀌었습니다.");
			});
	}

	// READY면 다운로드 주소를 새로 만든다. 서명만 하므로 저장소에 접속하지 않는다.
	private PdfView view(PdfExport job) {
		if (job.getStatus() != PdfStatus.READY) {
			return new PdfView(job.getId(), job.getStatus(), job.getFailureReason(), null, null);
		}
		DownloadUrl download = storage.presignDownload(job.getFileKey(), properties.downloadUrlTtl());
		return new PdfView(job.getId(), PdfStatus.READY, null, download.url().toString(), download.expiresAt());
	}

}
