package com.simplyslides.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;

import org.junit.jupiter.api.Test;

class ContentSecurityPolicyTests {

	@Test
	void 우리_서버_밖에서는_이미지_주소와_업로드_주소만_연다() {
		String policy = ContentSecurityPolicy.build(List.of("https://img.example.com/images"),
				URI.create("https://account.r2.example.com"));

		assertThat(policy.split("; ")).containsExactly("default-src 'self'", "script-src 'self'", "style-src 'self'",
				"img-src 'self' blob: https://img.example.com", "font-src 'self'",
				"connect-src 'self' https://account.r2.example.com", "object-src 'none'", "base-uri 'none'",
				"frame-ancestors 'none'", "form-action 'self'");
	}

	@Test
	void 주소는_경로를_뺀_출처로_적고_같은_출처는_한_번만_적는다() {
		// 로컬 compose: 브라우저는 localhost:9000, PDF를 만드는 크롬은 minio:9000으로 이미지를 받는다.
		String policy = ContentSecurityPolicy.build(
				List.of("http://localhost:9000/images", "http://minio:9000/images", "http://localhost:9000/other"),
				URI.create("http://localhost:9000"));

		assertThat(policy).contains("img-src 'self' blob: http://localhost:9000 http://minio:9000;")
			.contains("connect-src 'self' http://localhost:9000;");
	}

	@Test
	void 인라인_스크립트와_eval과_모든_출처를_여는_값은_없다() {
		String policy = ContentSecurityPolicy.build(List.of("https://img.example.com/images"),
				URI.create("https://account.r2.example.com"));

		assertThat(policy).doesNotContain("unsafe-inline").doesNotContain("unsafe-eval").doesNotContain("*").doesNotContain("data:");
	}

}
