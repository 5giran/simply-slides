package com.simplyslides.urlimport;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * 바깥 인터넷으로 나가는 두 가지 일: 이름을 IP로 풀기, 그 IP에 TCP로 연결하기.
 * 주소를 검사하는 규칙(PublicAddress)은 여기 없다. 여기는 규칙을 통과한 뒤에 실제로 전선을 타는 부분이다.
 *
 * 테스트는 이 클래스의 맨 아래 두 메서드만 바꿔 끼운다(lookup, wire). 가짜 웹 서버가 루프백에 떠 있어서,
 * "공개 IP로 가는 연결"을 그 서버에 꽂아야 하기 때문이다. 규칙은 운영 코드 그대로 돌기 때문에
 * "테스트에서는 루프백 허용" 같은 설정이 필요 없다. 바꿔 끼우려면 설정이 아니라 새 클래스를 써서 빈으로 등록해야 한다.
 */
@Component
public class OutboundNetwork {

	// 동시에 도는 이름 풀이의 상한. 내려받기 동시 실행 수(2)보다 넉넉하게 둔다: 시간을 넘겨 버려 둔 풀이가 잠시 남아 있을 수 있다.
	private static final int MAX_LOOKUPS = 8;

	/**
	 * 이름 풀이를 대신 돌리는 스레드. JDK의 이름 풀이(InetAddress.getAllByName)는 시간 상한을 받지 않는다.
	 * 느린 DNS 서버를 가리키는 이름 하나가 내려받기 자리를 수십 초 붙잡지 않게, 다른 스레드에서 풀고 정해진 시간만 기다린다.
	 * 기다리는 줄이 없다(SynchronousQueue). 스레드가 모두 묶여 있으면 새 풀이는 바로 실패한다.
	 */
	private final ExecutorService lookups = new ThreadPoolExecutor(0, MAX_LOOKUPS, 30, TimeUnit.SECONDS,
			new SynchronousQueue<>(), Thread.ofPlatform().name("url-import-dns-", 1).daemon().factory());

	/**
	 * 이름을 IP로 푼다. IP를 그대로 적은 주소는 그 IP가 온다(DNS를 묻지 않는다).
	 *
	 * @throws UnknownHostException 없는 이름
	 * @throws SocketTimeoutException timeout 안에 풀리지 않음
	 */
	public InetAddress[] resolve(String host, Duration timeout) throws IOException {
		Future<InetAddress[]> lookup;
		try {
			lookup = lookups.submit(() -> lookup(host));
		}
		catch (RejectedExecutionException busy) {
			throw new IOException("이름 풀이가 밀려 있음");
		}
		try {
			return lookup.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (TimeoutException tooSlow) {
			lookup.cancel(true);
			throw new SocketTimeoutException("이름 풀이 시간 초과");
		}
		catch (ExecutionException failed) {
			if (failed.getCause() instanceof UnknownHostException unknown) {
				throw unknown;
			}
			throw new IOException("이름 풀이 실패", failed.getCause());
		}
		catch (InterruptedException stopping) {
			lookup.cancel(true);
			Thread.currentThread().interrupt();
			throw new IOException("이름 풀이 중단");
		}
	}

	/**
	 * 이 IP에 TCP로 연결한다. 이름이 아니라 IP 객체를 받으므로, 여기서 이름을 다시 풀 일이 없다.
	 * 받은 IP는 호출한 쪽이 이미 검사한 것이다. 검사한 주소와 연결하는 주소가 같은 객체다.
	 */
	public Socket connect(InetAddress address, int port, Duration timeout) throws IOException {
		Socket socket = new Socket();
		try {
			// 0은 "끝없이 기다림"이라는 뜻이라서 1ms 아래로는 내려가지 않게 한다.
			socket.connect(wire(address, port), Math.toIntExact(Math.max(1, timeout.toMillis())));
			return socket;
		}
		catch (IOException failed) {
			socket.close();
			throw failed;
		}
	}

	// 아래 둘이 실제로 바깥에 닿는 곳이다. 테스트의 가짜 인터넷은 이 둘만 바꾼다. 시간 상한과 소켓을 다루는 위의 코드는 그대로 돈다.

	/** 운영체제의 이름 풀이에 묻는다. */
	protected InetAddress[] lookup(String host) throws UnknownHostException {
		return InetAddress.getAllByName(host);
	}

	/** 이 IP와 포트로 가는 연결을 꽂을 곳. 운영에서는 그 IP와 포트 그대로다. */
	protected SocketAddress wire(InetAddress address, int port) throws IOException {
		return new InetSocketAddress(address, port);
	}

	@PreDestroy
	void shutdown() {
		lookups.shutdownNow();
	}

}
