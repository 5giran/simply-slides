package com.simplyslides.slide;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * 슬라이드 한 장. 내용은 레이아웃마다 칸 구성이 달라서 JSON 문자열 한 칸에 둔다.
 */
@Entity
public class Slide {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// 덱 엔티티를 연결하지 않고 ID만 둔다. 슬라이드는 항상 "이 덱의 슬라이드"로 조회한다.
	private Long deckId;

	// 0부터 빈틈없이 이어진다. 0은 앞표지, 마지막은 뒷표지.
	private int position;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Layout layout;

	// 검증을 통과한 내용의 JSON. MySQL JSON 컬럼에 문자열로 넣고 문자열로 읽는다.
	@Column(columnDefinition = "json")
	private String content;

	protected Slide() {
	}

	public Slide(Long deckId, int position, Layout layout, String content) {
		this.deckId = deckId;
		this.position = position;
		this.layout = layout;
		this.content = content;
	}

	public Long getId() {
		return id;
	}

	public Long getDeckId() {
		return deckId;
	}

	public int getPosition() {
		return position;
	}

	public Layout getLayout() {
		return layout;
	}

	public String getContent() {
		return content;
	}

}
