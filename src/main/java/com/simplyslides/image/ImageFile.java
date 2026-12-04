package com.simplyslides.image;

import java.time.Instant;
import java.util.List;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * 이미지 파일. 내용 해시 기준으로 전역에 한 벌만 있고 여러 덱이 함께 쓴다.
 * 이 PR에서는 조회에만 쓴다. 행을 만드는 일(업로드·처리)은 이미지 기능에서 한다.
 */
@Entity
public class ImageFile {

	// 서버가 만드는 WebP의 가로 크기. 원본보다 큰 크기는 만들지 않는다.
	static final List<Integer> VARIANT_WIDTHS = List.of(480, 1080, 1920);

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@JdbcTypeCode(SqlTypes.CHAR)
	@Column(length = 64)
	private String contentHash;

	private String originalKey;

	private int width;

	private int height;

	@JdbcTypeCode(SqlTypes.CHAR)
	@Column(length = 7)
	private String dominantColor;

	private boolean processed;

	private Instant createdAt;

	protected ImageFile() {
	}

	/**
	 * 이 파일에 있는 WebP 크기. 저장하지 않고 원본 가로 크기로 계산한다(저장한 값과 실제 파일이 어긋날 일이 없다).
	 * 원본이 가장 작은 크기보다도 작으면 원본 크기 하나만 있다.
	 */
	public List<Integer> variantWidths() {
		List<Integer> widths = VARIANT_WIDTHS.stream().filter(w -> w <= width).toList();
		return widths.isEmpty() ? List.of(width) : widths;
	}

	/** 크기별 WebP의 스토리지 키. 이름에 내용 해시가 들어 있어서 내용이 바뀌면 주소도 바뀐다. */
	public String variantKey(int variantWidth) {
		return contentHash + "/" + variantWidth + ".webp";
	}

	public Long getId() {
		return id;
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	public String getDominantColor() {
		return dominantColor;
	}

	public boolean isProcessed() {
		return processed;
	}

}
