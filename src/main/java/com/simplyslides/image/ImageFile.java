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
 * 크기별 WebP와 원본이 저장소에 모두 올라간 뒤에 행을 만든다. 그래서 행이 있으면 파일도 있다.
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

	public ImageFile(String contentHash, String originalKey, int width, int height, String dominantColor,
			Instant now) {
		this.contentHash = contentHash;
		this.originalKey = originalKey;
		this.width = width;
		this.height = height;
		this.dominantColor = dominantColor;
		this.processed = true;
		this.createdAt = now;
	}

	/**
	 * 이 파일에 있는 WebP 크기. 저장하지 않고 원본 가로 크기로 계산한다(저장한 값과 실제 파일이 어긋날 일이 없다).
	 * 원본이 가장 작은 크기보다도 작으면 원본 크기 하나만 있다.
	 */
	public List<Integer> variantWidths() {
		return variantWidths(width);
	}

	/** 원본 가로 크기가 이럴 때 만드는 WebP 크기. 변환할 때와 조회할 때 같은 규칙을 쓴다. */
	static List<Integer> variantWidths(int originalWidth) {
		List<Integer> widths = VARIANT_WIDTHS.stream().filter(w -> w <= originalWidth).toList();
		return widths.isEmpty() ? List.of(originalWidth) : widths;
	}

	/** 크기별 WebP의 스토리지 키. 이름에 내용 해시가 들어 있어서 내용이 바뀌면 주소도 바뀐다. */
	public String variantKey(int variantWidth) {
		return variantKey(contentHash, variantWidth);
	}

	static String variantKey(String contentHash, int variantWidth) {
		return contentHash + "/" + variantWidth + ".webp";
	}

	public Long getId() {
		return id;
	}

	public String getContentHash() {
		return contentHash;
	}

	public String getOriginalKey() {
		return originalKey;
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
