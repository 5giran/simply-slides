#!/usr/bin/env node
// 성능 측정 계획 2번·6번: 휴대폰 크기의 브라우저가 받는 양 (perf/image-size/README.md).
//
// 헤드리스 Chrome을 휴대폰 크기(폭 390px, 높이 844px, 화면 배율 3)로 띄워 주소를 열고, 끝까지 스크롤하면서
// 네트워크 요청을 모두 적는다. 그다음 Chrome을 껐다가 같은 프로필로 다시 켜서(디스크 캐시만 남는다) 한 번 더 한다.
// 재생 화면이면 [스크롤] 버튼을 눌러 스크롤 보기로 바꾼 뒤 스크롤한다.
// 의존성이 없다. Node 22 이상(내장 WebSocket)과 Chrome이 있으면 된다. Chrome DevTools Protocol을 직접 쓴다.
//
//   node perf/image-size/scroll.mjs <주소> [--json 결과.json] [--port 9222] [--visits 2] [--width 390] [--height 844] [--scale 3]

import { spawn } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';

const args = process.argv.slice(2);
const url = args[0];
const option = (name, fallback) => {
	const at = args.indexOf(`--${name}`);
	return at === -1 ? fallback : args[at + 1];
};
if (!url) {
	console.error('주소가 없다. 쓰는 법은 파일 맨 위에 있다.');
	process.exit(1);
}
const CHROME = process.env.CHROME ?? '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const PORT = Number(option('port', 9222));
const VISITS = Number(option('visits', 2));
const VIEWPORT = { width: Number(option('width', 390)), height: Number(option('height', 844)), deviceScaleFactor: Number(option('scale', 3)), mobile: true };
// 이 시간 동안 진행 중인 요청이 없으면 다 받은 것으로 본다.
const IDLE_MS = 1500;
const IDLE_TIMEOUT_MS = 120_000;

/** Chrome 하나를 띄우고 탭 하나에 붙는다. send(메서드, 인자), on(이벤트, 함수), close()를 돌려준다. */
async function launch(profile) {
	const chrome = spawn(CHROME, ['--headless=new', `--remote-debugging-port=${PORT}`, `--user-data-dir=${profile}`,
		'--no-first-run', '--no-default-browser-check', '--disable-gpu', '--hide-scrollbars', 'about:blank'], { stdio: 'ignore' });
	const exited = new Promise((resolve) => chrome.once('exit', resolve));
	let version;
	for (let attempt = 0; attempt < 100 && !version; attempt++) {
		await sleep(100);
		version = await fetch(`http://127.0.0.1:${PORT}/json/version`).then((r) => r.json()).catch(() => null);
	}
	if (!version) {
		chrome.kill();
		throw new Error(`Chrome이 ${PORT} 포트에서 뜨지 않았다(다른 것이 쓰고 있으면 --port로 바꾼다)`);
	}
	const socket = new WebSocket(version.webSocketDebuggerUrl);
	await new Promise((resolve, reject) => {
		socket.onopen = resolve;
		socket.onerror = reject;
	});
	let nextId = 1;
	const pending = new Map();
	const listeners = new Map();
	socket.onmessage = ({ data }) => {
		const message = JSON.parse(data);
		if (message.id) {
			const { resolve, reject } = pending.get(message.id);
			pending.delete(message.id);
			message.error ? reject(new Error(message.error.message)) : resolve(message.result);
		}
		else {
			(listeners.get(message.method) ?? []).forEach((listener) => listener(message.params));
		}
	};
	let sessionId;
	const send = (method, params = {}) => new Promise((resolve, reject) => {
		const id = nextId++;
		pending.set(id, { resolve, reject });
		socket.send(JSON.stringify({ id, method, params, sessionId }));
	});
	const { targetId } = await send('Target.createTarget', { url: 'about:blank' });
	({ sessionId } = await send('Target.attachToTarget', { targetId, flatten: true }));
	return {
		chrome: version.Browser,
		send,
		on: (method, listener) => listeners.set(method, [...(listeners.get(method) ?? []), listener]),
		async close() {
			sessionId = undefined;
			// 스스로 끝나게 해야 디스크 캐시가 프로필에 온전히 남는다.
			await send('Browser.close').catch(() => {});
			await Promise.race([exited, sleep(5000).then(() => chrome.kill())]);
		},
	};
}

/** 한 번의 방문: 열기 → (재생 화면이면 스크롤 보기로) → 끝까지 스크롤. 요청 목록과 화면의 <img> 상태를 돌려준다. */
async function visit(profile) {
	const browser = await launch(profile);
	const { send, on } = browser;
	const requests = new Map();
	const inflight = new Set();
	let lastActivity = Date.now();
	on('Network.requestWillBeSent', ({ requestId, request, type }) => {
		if (request.url.startsWith('data:') || request.url === 'about:blank') {
			return;
		}
		requests.set(requestId, { url: request.url, type, status: null, cache: null, wireBytes: 0, bodyBytes: 0, done: false });
		inflight.add(requestId);
		lastActivity = Date.now();
	});
	on('Network.responseReceived', ({ requestId, response }) => {
		const entry = requests.get(requestId);
		if (entry) {
			entry.status = response.status;
			entry.cache = response.fromDiskCache ? 'disk' : response.fromPrefetchCache ? 'prefetch' : entry.cache;
		}
	});
	// 실제로 오간 상태 코드. 캐시를 재검증한 요청은 responseReceived에는 200으로 보이고 여기에는 304로 보인다.
	on('Network.responseReceivedExtraInfo', ({ requestId, statusCode }) => {
		const entry = requests.get(requestId);
		if (entry) {
			entry.wireStatus = statusCode;
		}
	});
	on('Network.requestServedFromCache', ({ requestId }) => {
		const entry = requests.get(requestId);
		if (entry) {
			entry.cache ??= 'memory';
		}
	});
	on('Network.dataReceived', ({ requestId, dataLength }) => {
		const entry = requests.get(requestId);
		if (entry) {
			entry.bodyBytes += dataLength;
		}
	});
	const finish = (requestId, wireBytes) => {
		const entry = requests.get(requestId);
		if (entry) {
			// 네트워크로 실제 받은 바이트(응답 헤더 포함, 전송 압축이 적용된 크기). 캐시에서 꺼낸 요청은 0이다.
			entry.wireBytes = wireBytes;
			entry.done = true;
		}
		inflight.delete(requestId);
		lastActivity = Date.now();
	};
	on('Network.loadingFinished', ({ requestId, encodedDataLength }) => finish(requestId, encodedDataLength));
	on('Network.loadingFailed', ({ requestId }) => finish(requestId, 0));

	const idle = async () => {
		const started = Date.now();
		while (inflight.size > 0 || Date.now() - lastActivity < IDLE_MS) {
			if (Date.now() - started > IDLE_TIMEOUT_MS) {
				throw new Error(`요청 ${inflight.size}개가 ${IDLE_TIMEOUT_MS / 1000}초 안에 끝나지 않았다`);
			}
			await sleep(100);
		}
	};
	const evaluate = async (expression) => {
		const { result, exceptionDetails } = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
		if (exceptionDetails) {
			throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
		}
		return result.value;
	};
	const snapshot = () => [...requests.values()].map((entry) => ({ ...entry }));

	try {
		await send('Network.enable');
		await send('Page.enable');
		await send('Emulation.setDeviceMetricsOverride', VIEWPORT);
		await send('Emulation.setTouchEmulationEnabled', { enabled: true });
		await send('Page.navigate', { url });
		await idle();
		const opened = snapshot();

		// 재생 화면이면 스크롤 보기로 바꾼다.
		if (await evaluate(`!!document.querySelector('[data-key="mode"]')`)) {
			await evaluate(`document.querySelector('[data-key="mode"]').click()`);
			await idle();
		}
		// 화면 높이의 0.8배씩 내려간다. 끝에 닿고 높이가 더 늘지 않으면 멈춘다.
		await evaluate(`(async () => {
			const scroller = document.querySelector('.player__scroll') ?? document.scrollingElement;
			for (let still = 0; still < 8;) {
				const before = scroller.scrollTop;
				scroller.scrollTop += Math.round(scroller.clientHeight * 0.8);
				await new Promise((resolve) => setTimeout(resolve, 200));
				still = scroller.scrollTop === before ? still + 1 : 0;
			}
		})()`);
		await idle();
		const images = await evaluate(`[...document.querySelectorAll('img')].map((img) => ({
			src: img.currentSrc,
			loaded: img.complete && img.naturalWidth > 0,
			slot: img.closest('[data-layout]')?.dataset.layout ?? null,
			cssWidth: Math.round(img.closest('.image-slot')?.getBoundingClientRect().width ?? img.getBoundingClientRect().width),
			sizes: img.sizes || null,
		}))`);
		const environment = await evaluate(`({ innerWidth, innerHeight, devicePixelRatio, userAgent: navigator.userAgent })`);
		return { chrome: browser.chrome, environment, opened, scrolled: snapshot(), images };
	}
	finally {
		await browser.close();
	}
}

const variantWidth = (address) => Number(/\/(\d+)\.webp(\?|$)/.exec(address)?.[1] ?? 0) || null;
const isImage = (entry) => entry.type === 'Image';
const total = (entries) => entries.reduce((sum, entry) => sum + entry.wireBytes, 0);
const mb = (bytes) => `${(bytes / 1024 / 1024).toFixed(2)}MB`;
const kb = (bytes) => `${(bytes / 1024).toFixed(1)}KB`;

function summarize(entries) {
	const images = entries.filter(isImage);
	const fromNetwork = (list) => list.filter((entry) => entry.cache === null);
	return {
		requests: entries.length,
		wireBytes: total(entries),
		networkRequests: fromNetwork(entries).length,
		imageRequests: images.length,
		imageNetworkRequests: fromNetwork(images).length,
		imageWireBytes: total(images),
		imageBodyBytes: images.reduce((sum, entry) => sum + entry.bodyBytes, 0),
		otherWireBytes: total(entries) - total(images),
		failed: entries.filter((entry) => entry.status === null || entry.status >= 400).length,
	};
}

function report(visits) {
	const first = visits[0];
	console.log(`\n${first.chrome}, 화면 ${first.environment.innerWidth}x${first.environment.innerHeight}, 배율 ${first.environment.devicePixelRatio}\n`);
	console.log('| | 요청 | 네트워크로 받은 요청 | 받은 바이트 | 이미지 요청 | 네트워크로 받은 이미지 | 이미지 바이트 | 이미지 밖 바이트 | 실패 |');
	console.log('|---|--:|--:|--:|--:|--:|--:|--:|--:|');
	visits.forEach((one, index) => {
		for (const [label, entries] of [['열었을 때(스크롤 전)', one.opened], ['끝까지 스크롤', one.scrolled]]) {
			const s = summarize(entries);
			console.log(`| ${index + 1}번째 방문: ${label} | ${s.requests} | ${s.networkRequests} | ${mb(s.wireBytes)} (${s.wireBytes}) | ${s.imageRequests} | ${s.imageNetworkRequests} | ${mb(s.imageWireBytes)} (${s.imageWireBytes}) | ${kb(s.otherWireBytes)} | ${s.failed} |`);
		}
	});

	console.log('\n화면의 <img>가 고른 크기 (1번째 방문, 끝까지 스크롤한 뒤)\n');
	console.log('| 레이아웃 | 칸의 폭(CSS px) | sizes | 고른 가로 크기 | 장 수 |');
	console.log('|---|--:|---|--:|--:|');
	const groups = new Map();
	for (const img of first.images) {
		const key = [img.slot, img.cssWidth, img.sizes, variantWidth(img.src) ?? '원본'].join(' | ');
		groups.set(key, (groups.get(key) ?? 0) + 1);
	}
	[...groups.entries()].sort().forEach(([key, count]) => console.log(`| ${key} | ${count} |`));
	const notLoaded = first.images.filter((img) => !img.loaded).length;
	console.log(`\n<img> ${first.images.length}개 중 다 받지 못한 것 ${notLoaded}개`);

	console.log('\n받은 이미지 파일의 가로 크기별 (1번째 방문)\n');
	console.log('| 가로 크기 | 요청 | 바이트 | 평균 |');
	console.log('|--:|--:|--:|--:|');
	const byWidth = new Map();
	for (const entry of first.scrolled.filter(isImage)) {
		const key = variantWidth(entry.url) ?? '원본';
		const group = byWidth.get(key) ?? { count: 0, bytes: 0 };
		byWidth.set(key, { count: group.count + 1, bytes: group.bytes + entry.wireBytes });
	}
	[...byWidth.entries()].sort().forEach(([width, group]) => console.log(`| ${width} | ${group.count} | ${mb(group.bytes)} | ${kb(group.bytes / group.count)} |`));

	visits.slice(1).forEach((one, index) => {
		console.log(`\n${index + 2}번째 방문에서 네트워크로 다시 받은 요청\n`);
		console.log('| 주소 | 종류 | 상태 | 바이트 |');
		console.log('|---|---|--:|--:|');
		one.scrolled.filter((entry) => entry.cache === null)
			.forEach((entry) => console.log(`| ${new URL(entry.url).pathname.replace(/\/p\/.+/, '/p/{shareToken}')} | ${entry.type} | ${entry.wireStatus ?? entry.status} | ${entry.wireBytes} |`));
	});
}

const profile = mkdtempSync(join(tmpdir(), 'scroll-profile-'));
try {
	const visits = [];
	for (let number = 0; number < VISITS; number++) {
		visits.push(await visit(profile));
		console.error(`${number + 1}번째 방문 끝`);
	}
	if (option('json')) {
		writeFileSync(option('json'), JSON.stringify({ url: url.replace(/\/p\/.+/, '/p/{shareToken}'), viewport: VIEWPORT, visits }, null, 2));
	}
	report(visits);
}
finally {
	rmSync(profile, { recursive: true, force: true });
}
