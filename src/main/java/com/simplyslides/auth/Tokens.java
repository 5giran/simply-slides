package com.simplyslides.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 편집·공유 토큰을 만들고 해시한다. 토큰이 곧 권한이라서 원문은 응답으로 한 번만 나가고, DB에는 해시만 남는다.
 */
public final class Tokens {

	// 256비트. 명세의 하한(128비트)보다 길게 잡았다. URL에 들어가면 43글자다.
	static final int TOKEN_BYTES = 32;

	// 예측할 수 없는 난수를 만드는 생성기. 여러 스레드가 함께 써도 된다.
	private static final SecureRandom RANDOM = new SecureRandom();

	private Tokens() {
	}

	/** 새 토큰. URL에 그대로 넣을 수 있는 글자(A-Z, a-z, 0-9, -, _)만 쓴다. */
	public static String generate() {
		byte[] bytes = new byte[TOKEN_BYTES];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/**
	 * 토큰의 SHA-256 해시(16진수 64글자). DB 조회 키로 쓴다.
	 * 비밀번호와 달리 토큰은 추측할 수 없는 무작위 값이라, 일부러 느린 해시(bcrypt)를 쓸 이유가 없다.
	 */
	public static String sha256Hex(String token) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException e) {
			// SHA-256은 모든 JVM이 반드시 제공한다.
			throw new IllegalStateException(e);
		}
	}

}
