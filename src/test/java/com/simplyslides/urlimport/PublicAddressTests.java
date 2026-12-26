package com.simplyslides.urlimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.Inet4Address;
import java.net.InetAddress;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Issue #17 완료 조건: 연결하지 않는 주소 (docs/acceptance.md 5절 "주소 검사").
 * 규칙만 본다. 주소는 글자를 IP로 읽기만 한다(이름 풀이 없음).
 */
class PublicAddressTests {

	@ParameterizedTest
	@ValueSource(strings = { "127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.0.1", "169.254.169.254", "::1", "fc00::1" })
	void 사설_루프백_링크로컬_메타데이터_주소는_통과하지_못한다(String address) {
		assertThat(PublicAddress.allows(InetAddress.ofLiteral(address))).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { "8.8.8.8", "1.1.1.1", "93.184.216.34", "172.15.255.255", "172.32.0.0", "100.63.255.255",
			"100.128.0.0", "126.255.255.255", "128.0.0.1", "169.253.255.255", "192.167.255.255", "223.255.255.255",
			"2606:4700::1111", "2a00:1450:4001:81b::200e" })
	void 공개_인터넷_주소는_통과한다_차단_대역의_바로_바깥도(String address) {
		assertThat(PublicAddress.allows(InetAddress.ofLiteral(address))).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "172.31.255.255", "100.64.0.0", "100.127.255.255", "10.255.255.255", "127.255.255.255",
			"169.254.0.1", "192.168.255.255" })
	void 차단_대역의_안쪽_끝_주소는_통과하지_못한다(String address) {
		assertThat(PublicAddress.allows(InetAddress.ofLiteral(address))).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { "0.0.0.0", "0.1.2.3", "192.0.2.1", "198.51.100.1", "203.0.113.1", "198.18.0.1",
			"224.0.0.1", "240.0.0.1", "255.255.255.255" })
	void 영_주소와_문서용_시험용_멀티캐스트_예약_주소는_통과하지_못한다(String address) {
		assertThat(PublicAddress.allows(InetAddress.ofLiteral(address))).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = {
			// IPv4를 IPv6로 감싼 주소(매핑)
			"::ffff:127.0.0.1", "::ffff:10.0.0.1", "::ffff:a9fe:a9fe",
			// 예전 방식으로 IPv4를 담은 주소
			"::127.0.0.1",
			// 6to4(2002:{IPv4}::)와 Teredo, NAT64(64:ff9b::{IPv4})
			"2002:7f00:1::", "2002:a9fe:a9fe::1", "2001:0:7f00:1::1", "64:ff9b::7f00:1",
			// 지정되지 않은 주소, 링크로컬, 예전 사이트로컬, ULA, 멀티캐스트, 문서용
			"::", "fe80::1", "fec0::1", "fd12:3456:789a::1", "ff02::1", "2001:db8::1" })
	void IPv4를_담은_IPv6와_공개_대역_밖의_IPv6는_통과하지_못한다(String address) {
		assertThat(PublicAddress.allows(InetAddress.ofLiteral(address))).isFalse();
	}

	@Test
	void IPv4를_감싼_IPv6는_자바가_IPv4_주소로_읽어서_IPv4_규칙을_탄다() {
		// 감싼 주소가 공개 주소면 통과한다. 감쌌다는 이유만으로 막는 것이 아니라 안에 든 주소를 본다.
		InetAddress wrappedPublic = InetAddress.ofLiteral("::ffff:8.8.8.8");

		assertThat(wrappedPublic).isInstanceOf(Inet4Address.class);
		assertThat(PublicAddress.allows(wrappedPublic)).isTrue();
	}

}
