package com.simplyslides.pdf;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * PDF 내보내기 작업. "이 덱의 이 버전" 하나에 행이 하나다(유니크 키 deck_id + deck_version).
 * setter가 없다. 상태는 PdfExportRepository의 조건부 UPDATE로만 바꾼다("지금 이 상태일 때만" 바꾸는 조건을 SQL 한 줄에 담는다).
 */
@Entity
public class PdfExport {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long deckId;

	// 요청을 받은 순간의 덱 버전. PDF의 내용은 이 버전의 덱과 같아야 한다.
	private long deckVersion;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private PdfStatus status;

	// READY일 때만 있다. 비공개 버킷 안의 자리.
	private String fileKey;

	private String failureReason;

	private Instant createdAt;

	private Instant updatedAt;

	protected PdfExport() {
	}

	private PdfExport(Long deckId, long deckVersion, Instant now) {
		this.deckId = deckId;
		this.deckVersion = deckVersion;
		this.status = PdfStatus.QUEUED;
		this.createdAt = now;
		this.updatedAt = now;
	}

	public static PdfExport queued(Long deckId, long deckVersion, Instant now) {
		return new PdfExport(deckId, deckVersion, now);
	}

	public Long getId() {
		return id;
	}

	public Long getDeckId() {
		return deckId;
	}

	public long getDeckVersion() {
		return deckVersion;
	}

	public PdfStatus getStatus() {
		return status;
	}

	public String getFileKey() {
		return fileKey;
	}

	public String getFailureReason() {
		return failureReason;
	}

}
