package com.simplyslides.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.unit.DataSize;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.support.FakePixabay;

/**
 * 캐시(Redis)에 닿지 못할 때 (docs/acceptance.md 4절). 스프링 컨텍스트 없이 객체를 직접 만든다.
 * Redis 주소로 아무도 듣지 않는 포트를 준다. 연결이 실제로 거절된다.
 */
class StockCacheDownTests {

	FakePixabay pixabay;

	LettuceConnectionFactory deadRedis;

	StockPhotoService service;

	@BeforeEach
	void setUp() {
		pixabay = new FakePixabay();
		deadRedis = new LettuceConnectionFactory("127.0.0.1", 1);
		deadRedis.afterPropertiesSet();
		deadRedis.start();
		StockProperties properties = new StockProperties(URI.create(pixabay.apiUrl()), FakePixabay.API_KEY,
				Duration.ofSeconds(1), Duration.ofHours(24), Duration.ofSeconds(10),
				new StockProperties.Download(Set.of(pixabay.origin()), Duration.ofSeconds(1), Duration.ofSeconds(1),
						DataSize.ofMegabytes(20), 3));
		service = new StockPhotoService(new PixabayClient(properties),
				new StockCache(new StringRedisTemplate(deadRedis), properties), properties);
	}

	@AfterEach
	void tearDown() {
		deadRedis.destroy();
		pixabay.close();
	}

	@Test
	void 캐시에_닿지_못하면_Pixabay를_부르지_않고_빈_목록과_available_false를_반환한다() {
		SearchResult result = service.search("cat", 1);

		assertThat(result.available()).isFalse();
		assertThat(result.photos()).isEmpty();
		assertThat(pixabay.apiCalls()).isEmpty();
	}

	@Test
	void 캐시에_닿지_못하면_가져오기의_사진_조회도_Pixabay를_부르지_않고_503_STOCK_UNAVAILABLE이다() {
		assertThatThrownBy(() -> service.find(113735)).isInstanceOfSatisfying(ApiException.class, e -> {
			assertThat(e.getErrorCode()).isEqualTo(ErrorCode.STOCK_UNAVAILABLE);
			assertThat(e.getRetryAfter()).isEqualTo(Duration.ofSeconds(10));
		});
		assertThat(pixabay.apiCalls()).isEmpty();
	}

}
