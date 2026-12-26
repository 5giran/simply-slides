package com.simplyslides.urlimport;

import java.net.InetAddress;
import java.util.List;

/**
 * 서버가 대신 접속해도 되는 주소인가. 공개 인터넷 주소만 통과한다(docs/spec.md "URL로 가져오기").
 *
 * 검사하는 것은 주소의 글자가 아니라 이름을 풀어 얻은 IP다. localhost, 10진수로 쓴 주소, 내부 IP를 가리키는 공개 도메인은
 * 글자로는 걸러지지 않지만, 풀고 나면 모두 여기서 같은 IP로 보인다.
 *
 * 대역은 설정값이 아니라 상수다. 설정으로 빼면 "테스트에서는 루프백 허용" 같은 값이 운영에 들어갈 길이 생긴다.
 * 테스트는 이 규칙을 건드리지 않고 소켓이 닿는 곳만 바꾼다(OutboundNetwork).
 */
final class PublicAddress {

	/** 주소 대역 하나(CIDR). 예: 10.0.0.0/8은 앞 8비트가 10인 주소 전부다. */
	private record Range(byte[] network, int prefixLength) {

		static Range of(String cidr) {
			int slash = cidr.indexOf('/');
			return new Range(InetAddress.ofLiteral(cidr.substring(0, slash)).getAddress(),
					Integer.parseInt(cidr.substring(slash + 1)));
		}

		// 앞 prefixLength비트가 같으면 이 대역 안이다. IPv4 대역은 IPv4 주소만, IPv6 대역은 IPv6 주소만 담는다.
		boolean contains(byte[] address) {
			if (address.length != network.length) {
				return false;
			}
			for (int bit = 0; bit < prefixLength; bit++) {
				int mask = 0x80 >> (bit % 8);
				if ((address[bit / 8] & mask) != (network[bit / 8] & mask)) {
					return false;
				}
			}
			return true;
		}

	}

	// IPv4에서 공개 인터넷 주소가 아닌 대역(IANA IPv4 Special-Purpose Address Registry에서 전역으로 닿지 않는 것).
	private static final List<Range> BLOCKED_IPV4 = List.of(
			// "이 네트워크". 0.0.0.0으로 연결하면 리눅스는 자기 자신(루프백)에 닿는다.
			Range.of("0.0.0.0/8"),
			// 사설. docker compose 내부망(MySQL, Redis, Gotenberg)이 172.16.0.0/12 안에 있다.
			Range.of("10.0.0.0/8"), Range.of("172.16.0.0/12"), Range.of("192.168.0.0/16"),
			// 통신사 내부 NAT(CGNAT). 클라우드가 내부망 주소로 쓰기도 한다.
			Range.of("100.64.0.0/10"),
			// 루프백
			Range.of("127.0.0.0/8"),
			// 링크로컬. 169.254.169.254는 클라우드 메타데이터 주소다(서버의 임시 자격 증명을 내준다).
			Range.of("169.254.0.0/16"),
			// IETF 프로토콜 할당, 문서용(TEST-NET 1~3), 장비 성능 시험용
			Range.of("192.0.0.0/24"), Range.of("192.0.2.0/24"), Range.of("198.51.100.0/24"),
			Range.of("203.0.113.0/24"), Range.of("198.18.0.0/15"),
			// 멀티캐스트(224.0.0.0/4), 예약(240.0.0.0/4), 브로드캐스트(255.255.255.255)
			Range.of("224.0.0.0/3"));

	// IPv6는 거꾸로 본다. 공개 인터넷에 쓰는 대역은 이것 하나다(전역 유니캐스트).
	// 루프백(::1), ULA(fc00::/7), 링크로컬(fe80::/10), 멀티캐스트(ff00::/8), IPv4를 담은 주소(::/96, NAT64 64:ff9b::/96)는 모두 이 밖이다.
	private static final Range GLOBAL_UNICAST_IPV6 = Range.of("2000::/3");

	// 전역 유니캐스트 안에서도 받지 않는 대역.
	private static final List<Range> BLOCKED_IPV6 = List.of(
			// IETF 프로토콜 할당. Teredo(2001::/32)가 여기 있다: 주소 안에 IPv4 주소를 품는다.
			Range.of("2001::/23"),
			// 6to4: 주소 안에 IPv4 주소를 품는다(2002:7f00:1:: 은 127.0.0.1이다).
			Range.of("2002::/16"),
			// 문서용
			Range.of("2001:db8::/32"), Range.of("3fff::/20"));

	private PublicAddress() {
	}

	/**
	 * IPv4를 IPv6로 감싼 주소(::ffff:127.0.0.1)는 자바가 만들 때 IPv4 주소로 바꿔 준다. 그래서 IPv4 규칙을 탄다.
	 * 바꿔 주지 않는 경우가 있더라도 ::ffff:0:0/96은 전역 유니캐스트 밖이라 막힌다.
	 */
	static boolean allows(InetAddress address) {
		byte[] bytes = address.getAddress();
		if (bytes.length == 4) {
			return BLOCKED_IPV4.stream().noneMatch(range -> range.contains(bytes));
		}
		return GLOBAL_UNICAST_IPV6.contains(bytes) && BLOCKED_IPV6.stream().noneMatch(range -> range.contains(bytes));
	}

}
