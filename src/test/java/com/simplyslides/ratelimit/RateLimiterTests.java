package com.simplyslides.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Spring과 Redis를 띄우지 않고 확인하는 것: 배포되는 기본 숫자, Redis 장애 때의 동작. */
class RateLimiterTests {

	@Test
	void 배포되는_기본값은_1분에_덱_생성_10_업로드_URL_60_소재_검색_30_소재_가져오기_30_PDF_5_URL_가져오기_10이다() throws Exception {
		// 테스트 설정(config/application.properties)이 덮어쓰기 전의, 운영에 나가는 파일을 읽는다.
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().addLast(new ResourcePropertySource(new ClassPathResource("application.properties")));

		RateLimitProperties properties = Binder.get(environment).bind("app.rate-limit", RateLimitProperties.class).get();

		assertThat(properties.window()).isEqualTo(Duration.ofMinutes(1));
		assertThat(properties.limits()).isEqualTo(
				Map.of(RateLimitTarget.DECK_CREATE, 10, RateLimitTarget.UPLOAD_URL, 60, RateLimitTarget.STOCK_SEARCH, 30,
						RateLimitTarget.STOCK_IMPORT, 30, RateLimitTarget.PDF, 5, RateLimitTarget.URL_IMPORT, 10));
	}

	@Test
	void 횟수가_없는_대상이_있으면_설정을_만들_수_없다() {
		assertThatCode(() -> new RateLimitProperties(Duration.ofMinutes(1), Map.of(RateLimitTarget.PDF, 5)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("DECK_CREATE");
	}

	@Test
	void Redis에_닿지_못하면_세지_않고_통과시킨다() {
		StringRedisTemplate redis = mock(StringRedisTemplate.class);
		when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
			.thenThrow(new RedisConnectionFailureException("Unable to connect to Redis"));
		RateLimitProperties properties = new RateLimitProperties(Duration.ofMinutes(1),
				Map.of(RateLimitTarget.DECK_CREATE, 1, RateLimitTarget.UPLOAD_URL, 1, RateLimitTarget.STOCK_SEARCH, 1,
						RateLimitTarget.STOCK_IMPORT, 1, RateLimitTarget.PDF, 1, RateLimitTarget.URL_IMPORT, 1));
		RateLimiter limiter = new RateLimiter(redis, properties, Clock.systemUTC());

		// 한도가 1인데 세 번 모두 통과한다.
		for (int i = 0; i < 3; i++) {
			assertThatCode(() -> limiter.check(RateLimitTarget.DECK_CREATE, "203.0.113.7")).doesNotThrowAnyException();
		}
		verify(redis, times(3)).execute(any(RedisScript.class), anyList(), any(Object[].class));
	}

}
