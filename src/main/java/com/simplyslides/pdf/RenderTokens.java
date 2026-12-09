package com.simplyslides.pdf;

import java.time.Duration;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.simplyslides.auth.Tokens;

/**
 * 렌더링 토큰: PDF 작업 하나가 인쇄용 조회(GET /api/print)를 한 번 읽을 수 있는 권한.
 * - 원문은 저장하지 않는다. Redis의 키가 토큰의 해시다(편집·공유 토큰과 같은 규칙).
 * - 값에 작업 ID, 덱 ID, 덱 버전을 묶는다. 인쇄용 조회는 이 버전의 덱만 내준다.
 * - 짧게 유효하고(TTL) 한 번 쓰면 사라진다.
 */
@Component
class RenderTokens {

	/** 토큰에 묶인 것: 어느 작업이, 어느 덱의 어느 버전을 그리는가. */
	record Grant(long jobId, long deckId, long deckVersion) {
	}

	private final StringRedisTemplate redis;

	private final Duration ttl;

	RenderTokens(StringRedisTemplate redis, PdfProperties properties) {
		this.redis = redis;
		this.ttl = properties.renderTokenTtl();
	}

	/** 새 토큰을 만들어 원문을 돌려준다. 원문은 Gotenberg에 넘기는 주소의 # 뒤에만 들어간다. */
	String issue(Grant grant) {
		String token = Tokens.generate();
		redis.opsForValue()
			.set(key(token), grant.jobId() + ":" + grant.deckId() + ":" + grant.deckVersion(), ttl);
		return token;
	}

	/**
	 * 토큰을 쓴다. 읽기와 지우기가 Redis 명령 하나(GETDEL)라서, 같은 토큰으로 동시에 둘이 와도 값을 받는 쪽은 하나뿐이다.
	 * 읽고 나서 따로 지우면 그 사이에 온 두 번째 요청도 값을 읽는다.
	 */
	Optional<Grant> consume(String token) {
		return Optional.ofNullable(redis.opsForValue().getAndDelete(key(token))).map(value -> {
			String[] parts = value.split(":");
			return new Grant(Long.parseLong(parts[0]), Long.parseLong(parts[1]), Long.parseLong(parts[2]));
		});
	}

	/** 렌더링이 끝난 토큰을 지운다. 아직 남아 있었으면(아무도 쓰지 않았으면) true. */
	boolean discard(String token) {
		return Boolean.TRUE.equals(redis.delete(key(token)));
	}

	static String key(String token) {
		return "pdf:render:" + Tokens.sha256Hex(token);
	}

}
