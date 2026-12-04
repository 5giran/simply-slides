package com.simplyslides.deck;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * 발표자료 한 벌. 읽기 전용으로 쓴다(setter 없음).
 * 덱을 바꾸는 일은 DeckRepository의 UPDATE 문으로만 한다. 버전을 "기대한 값일 때만 올리는" 조건을 SQL 한 줄에 담기 위해서다.
 */
@Entity
public class Deck {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private String title;

	// 토큰 원문은 어디에도 저장하지 않는다. SHA-256 해시(16진수 64글자)만 둔다.
	@JdbcTypeCode(SqlTypes.CHAR)
	@Column(length = 64)
	private String editTokenHash;

	@JdbcTypeCode(SqlTypes.CHAR)
	@Column(length = 64)
	private String shareTokenHash;

	// 덱이나 슬라이드가 바뀔 때마다 1 오른다. JPA @Version이 아니라 일반 컬럼이다(DeckVersionUpdater 참고).
	private long version;

	private Instant createdAt;

	private Instant updatedAt;

	// JPA가 DB에서 읽은 행으로 객체를 만들 때 쓰는 기본 생성자.
	protected Deck() {
	}

	public Deck(String title, String editTokenHash, String shareTokenHash, Instant now) {
		this.title = title;
		this.editTokenHash = editTokenHash;
		this.shareTokenHash = shareTokenHash;
		this.version = 0;
		this.createdAt = now;
		this.updatedAt = now;
	}

	public Long getId() {
		return id;
	}

	public String getTitle() {
		return title;
	}

	public long getVersion() {
		return version;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

}
