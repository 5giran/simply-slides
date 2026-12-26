package com.simplyslides.image;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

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

	/**
	 * Pixabay에서 가져오는 사진의 행. 올리는 단계가 없어서 처음부터 PROCESSING이다(서버가 내려받는 것도 처리의 일부다).
	 * 작가 이름과 링크는 서버가 Pixabay에서 받은 값이다. 요청에서 받지 않는다.
	 */
	public static DeckImage fromPixabay(Long deckId, String authorName, @Nullable String authorUrl,
			@Nullable String sourceUrl, Instant now) {
		DeckImage image = new DeckImage(deckId, ImageSource.PIXABAY, ImageStatus.PROCESSING, now);
		image.authorName = authorName;
		image.authorUrl = authorUrl;
		image.sourceUrl = sourceUrl;
		return image;
	}

	/**
	 * 주소에서 가져오는 이미지의 행. Pixabay처럼 올리는 단계가 없어서 처음부터 PROCESSING이다.
	 * 가져온 주소는 담지 않는다. 주소의 쿼리에 서명이나 토큰이 들어 있을 수 있고, sourceUrl은 공유 조회 응답에 나가는 칸이다.
	 */
	public static DeckImage fromUrl(Long deckId, Instant now) {
		return new DeckImage(deckId, ImageSource.URL, ImageStatus.PROCESSING, now);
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
