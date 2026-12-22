package com.simplyslides.ratelimit;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.HexFormat;

/**
 * 요청 횟수를 "누구" 앞으로 셀지 정한다.
 * IPv4는 주소 하나가 한 사람(또는 한 공유기)이다.
 * IPv6는 통신사가 가입자 한 명에게 /64 대역(주소 2^64개)을 통째로 준다. 주소 하나씩 세면 주소만 바꿔 가며 제한을 피할 수 있어서
 * 앞 64비트가 같은 주소를 한 사람으로 센다.
 */
public final class ClientKey {

	private static final int PREFIX_BYTES = 8; // 64비트

	private ClientKey() {
	}

	public static String of(String remoteAddr) {
		InetAddress address;
		try {
			// 글자 그대로의 IP만 받는다(이름을 주소로 바꾸는 DNS 조회를 하지 않는다).
			address = InetAddress.ofLiteral(remoteAddr);
		}
		catch (IllegalArgumentException | NullPointerException notAnIp) {
			// 서블릿 컨테이너는 항상 IP를 준다. 그렇지 않은 값이 와도 요청을 떨어뜨리지 않고 그 값 그대로 센다.
			return String.valueOf(remoteAddr);
		}
		if (address instanceof Inet6Address) {
			return HexFormat.of().formatHex(address.getAddress(), 0, PREFIX_BYTES) + "/64";
		}
		// IPv4와, IPv6로 감싼 IPv4(::ffff:1.2.3.4). 둘 다 같은 IPv4 주소로 센다.
		return address.getHostAddress();
	}

}
