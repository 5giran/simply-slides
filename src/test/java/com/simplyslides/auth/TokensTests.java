package com.simplyslides.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class TokensTests {

	@Test
	void 토큰은_URL에_그대로_넣을_수_있는_43글자다() {
		// 32바이트(256비트)를 패딩 없는 Base64 URL 방식으로 쓰면 43글자다.
		assertThat(Tokens.generate()).matches("[A-Za-z0-9_-]{43}");
	}

	@Test
	void 토큰은_만들_때마다_다르다() {
		Set<String> tokens = new HashSet<>();
		for (int i = 0; i < 1000; i++) {
			tokens.add(Tokens.generate());
		}

		assertThat(tokens).hasSize(1000);
	}

	@Test
	void 해시는_SHA_256의_16진수_64글자다() {
		// 알려진 값: SHA-256("abc")
		assertThat(Tokens.sha256Hex("abc"))
			.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

}
