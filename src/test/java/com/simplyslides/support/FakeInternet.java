package com.simplyslides.support;

import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.simplyslides.urlimport.OutboundNetwork;

/**
 * 가짜 인터넷. 테스트가 바깥으로 나가지 않게, 운영 코드가 바깥에 닿는 두 곳만 바꾼다.
 * - 이름 풀이: 테스트가 정한 이름만 풀린다. 진짜 DNS에는 묻지 않는다.
 * - 연결: 테스트가 정한 IP로 가는 연결만 이 컴퓨터의 가짜 웹 서버에 꽂는다. 나머지 IP에는 아무도 없다.
 *
 * 주소를 검사하는 규칙(PublicAddress)은 바꾸지 않는다. 규칙은 "이름이 풀린 IP"를 운영과 똑같이 본다.
 * 그래서 테스트의 가짜 웹 서버는 공개 IP(93.184.216.34 같은)인 척하고, 내부 IP로 풀리는 이름은 실제로 차단된다.
 * 무엇을 풀었고 어디에 연결하려 했는지 기억해서, 테스트가 "연결하지 않았다"를 확인한다.
 */
public class FakeInternet extends OutboundNetwork {

	// 이름 → 풀이의 답들. 풀 때마다 다음 답을 주고, 마지막 답은 계속 준다(DNS의 답이 바뀌는 경우를 만든다).
	private final Map<String, List<InetAddress[]>> names = new ConcurrentHashMap<>();

	private final Map<String, AtomicInteger> asked = new ConcurrentHashMap<>();

	private final Map<String, Duration> slowNames = new ConcurrentHashMap<>();

	// IP → 그 IP인 척하는 가짜 웹 서버의 포트(이 컴퓨터).
	private final Map<InetAddress, Integer> servers = new ConcurrentHashMap<>();

	private final List<String> lookups = new CopyOnWriteArrayList<>();

	private final List<String> connections = new CopyOnWriteArrayList<>();

	/** 이 이름은 이 IP들로 풀린다. */
	public void name(String host, String... ips) {
		names.put(host, List.<InetAddress[]>of(addresses(ips)));
	}

	/** 처음 물으면 first로, 그 뒤로는 later로 풀린다(검사한 뒤에 답을 바꾸는 DNS). */
	public void nameChanges(String host, String first, String later) {
		names.put(host, List.of(addresses(first), addresses(later)));
	}

	/** 이 이름은 delay 뒤에야 풀린다(느린 DNS). */
	public void slowName(String host, Duration delay, String ip) {
		name(host, ip);
		slowNames.put(host, delay);
	}

	/** 이 IP로 가는 연결은 이 컴퓨터의 이 포트(가짜 웹 서버)에 꽂힌다. */
	public void serve(String ip, int localPort) {
		servers.put(InetAddress.ofLiteral(ip), localPort);
	}

	/** 풀어 달라고 온 이름들. 온 순서대로. */
	public List<String> lookups() {
		return List.copyOf(lookups);
	}

	/** 연결하려 한 곳들("IP:포트"). 온 순서대로. 가짜 웹 서버에 꽂히지 않은 것도 들어 있다. */
	public List<String> connections() {
		return List.copyOf(connections);
	}

	public void reset() {
		names.clear();
		asked.clear();
		slowNames.clear();
		servers.clear();
		lookups.clear();
		connections.clear();
	}

	@Override
	protected InetAddress[] lookup(String host) throws UnknownHostException {
		lookups.add(host);
		Duration delay = slowNames.get(host);
		if (delay != null) {
			try {
				Thread.sleep(delay);
			}
			catch (InterruptedException stopped) {
				Thread.currentThread().interrupt();
			}
		}
		List<InetAddress[]> answers = names.get(host);
		if (answers != null) {
			int turn = asked.computeIfAbsent(host, name -> new AtomicInteger()).getAndIncrement();
			return answers.get(Math.min(turn, answers.size() - 1));
		}
		try {
			// IP를 그대로 적은 주소는 운영에서도 DNS를 묻지 않고 그 IP가 된다.
			return new InetAddress[] { InetAddress.ofLiteral(host) };
		}
		catch (IllegalArgumentException notAnAddress) {
			throw new UnknownHostException(host);
		}
	}

	@Override
	protected SocketAddress wire(InetAddress address, int port) throws ConnectException {
		connections.add(address.getHostAddress() + ":" + port);
		Integer localPort = servers.get(address);
		if (localPort == null) {
			throw new ConnectException("가짜 인터넷에 없는 주소: " + address.getHostAddress());
		}
		return new InetSocketAddress(InetAddress.getLoopbackAddress(), localPort);
	}

	private static InetAddress[] addresses(String... ips) {
		return Arrays.stream(ips).map(InetAddress::ofLiteral).toArray(InetAddress[]::new);
	}

}
