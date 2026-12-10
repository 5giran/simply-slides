package com.simplyslides.image;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;

/**
 * 덱이 쓰는 이미지(가져오기 한 건). 상태는 파일이 아니라 여기에 둔다. 파일은 여러 덱이 공유하고, 실패한 가져오기에는 파일이 없다.
 * setter가 없다. 상태는 DeckImageRepository의 조건부 UPDATE로만 바꾼다("지금 이 상태일 때만" 바꾸는 조건을 SQL 한 줄에 담는다).
 */
@Entity
public class DeckImage {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long deckId;

	// 처리 전에는 해시를 몰라서 비어 있다. LAZY: 덱 이미지를 읽을 때 파일 행을 자동으로 함께 읽지 않는다.
	@ManyToOne(fetch = FetchType.LAZY)
	private ImageFile imageFile;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private ImageSource source;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private ImageStatus status;

	private String failureReason;

	// 출처 표기 (Pixabay 작가와 링크, 사진 페이지 링크)
	private String authorName;

	private String authorUrl;

	private String sourceUrl;

	// 상태가 마지막으로 바뀐 시각. 공유 조회의 ETag에 들어간다.
	private Instant statusChangedAt;

	private Instant createdAt;

	protected DeckImage() {
	}

	private DeckImage(Long deckId, ImageSource source, ImageStatus status, Instant now) {
		this.deckId = deckId;
		this.source = source;
		this.status = status;
		this.statusChangedAt = now;
		this.createdAt = now;
	}

	/** 업로드 URL을 발급할 때 만드는 행. 파일은 아직 저장소에 없다. */
	public static DeckImage uploading(Long deckId, Instant now) {
		return new DeckImage(deckId, ImageSource.UPLOAD, ImageStatus.UPLOADING, now);
	}

	public Long getId() {
		return id;
	}

	public Long getDeckId() {
		return deckId;
	}

	public ImageFile getImageFile() {
		return imageFile;
	}

	public ImageSource getSource() {
		return source;
	}

	public ImageStatus getStatus() {
		return status;
	}

	public String getFailureReason() {
		return failureReason;
	}

	public String getAuthorName() {
		return authorName;
	}

	public String getAuthorUrl() {
		return authorUrl;
	}

	public String getSourceUrl() {
		return sourceUrl;
	}

	public Instant getStatusChangedAt() {
		return statusChangedAt;
	}

}
