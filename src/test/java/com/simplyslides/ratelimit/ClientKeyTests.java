package com.simplyslides.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClientKeyTests {

	@Test
	void IPv4는_주소_하나가_한_사람이다() {
		assertThat(ClientKey.of("203.0.113.7")).isEqualTo("203.0.113.7");
		assertThat(ClientKey.of("203.0.113.7")).isNotEqualTo(ClientKey.of("203.0.113.8"));
	}

	@Test
	void IPv6는_앞_64비트가_같으면_한_사람이다() {
		String home = ClientKey.of("2001:db8:1234:5678::1");

		assertThat(home).isEqualTo("20010db812345678/64");
		assertThat(ClientKey.of("2001:db8:1234:5678:aaaa:bbbb:cccc:dddd")).isEqualTo(home);
		// 같은 주소를 다르게 적어도 같다.
		assertThat(ClientKey.of("2001:0DB8:1234:5678:0:0:0:1")).isEqualTo(home);
		// 65번째 비트부터 다른 것이 아니라 64비트 안쪽이 다르면 다른 사람이다.
		assertThat(ClientKey.of("2001:db8:1234:5679::1")).isNotEqualTo(home);
	}

	@Test
	void IPv6로_감싼_IPv4는_그_IPv4와_같은_사람이다() {
		assertThat(ClientKey.of("::ffff:203.0.113.7")).isEqualTo(ClientKey.of("203.0.113.7"));
	}

	@Test
	void IP가_아닌_값은_그대로_쓰고_이름을_주소로_바꾸려_하지_않는다() {
		assertThat(ClientKey.of("example.com")).isEqualTo("example.com");
		assertThat(ClientKey.of("")).isEqualTo("");
	}

}
