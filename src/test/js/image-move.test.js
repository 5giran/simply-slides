import assert from 'node:assert/strict';
import { test } from 'node:test';

import { SLOT_RATIOS, coverCrop, imageBox, shownCrop } from '../../main/resources/static/js/image-fit.js';
import { KEY_MOVE, KEY_ZOOM, MAX_ZOOM, adjustCrop, gestureOf, onPhotoMove, storedCrop } from '../../main/resources/static/js/image-move.js';
import { deepFreeze } from './support.js';

const IMAGE_RATIOS = [4 / 3, 3 / 4, 16 / 9, 1, 3, 1 / 3];
const close = (actual, expected, message) => assert.ok(Math.abs(actual - expected) < 1e-6, `${message ?? ''} ${actual} ≠ ${expected}`);

// 서버(LayoutRules.isInsideImage)가 받는 조건
const insideImage = ({ x, y, width, height }) => x >= 0 && y >= 0 && width > 0 && height > 0 && x + width <= 1 + 1e-9 && y + height <= 1 + 1e-9;

// 4:3 사진을 16:9 칸에: 칸을 꽉 채우면 가로는 다 보이고 세로는 0.75만 보인다. 넣은 직후에는 가운데다.
const RATIO = 4 / 3;
const SLOT = 16 / 9;
const CENTER = deepFreeze({ x: 0, y: 0.125, width: 1, height: 0.75 });
const adjust = (crop, change) => adjustCrop(crop, change, RATIO, SLOT);

// ── 옮기기 ──

test('채우기 모드에서 손가락으로 끌어 보일 위치를 옮긴다: 사진은 손가락을 따라가고, 보일 영역은 반대로 움직인다', () => {
	// 아래로 칸 높이의 10%만큼 끌면 사진이 그만큼 내려오고, 그만큼 위쪽이 보인다
	const down = adjust(CENTER, { dy: 0.1 });

	close(down.y, 0.125 - 0.1 * 0.75);
	assert.deepEqual([down.x, down.width, down.height], [0, 1, 0.75]);
	// 칸에 그린 이미지 상자가 칸 높이의 10%만큼 내려와 있다
	close(imageBox({ crop: down }, RATIO, SLOT).y - imageBox({ crop: CENTER }, RATIO, SLOT).y, 0.1);
});

test('사진의 끝을 넘어 끌어도 영역은 원본 안에 있다(끝에서 멈춘다)', () => {
	assert.deepEqual(adjust(CENTER, { dy: 5 }), { x: 0, y: 0, width: 1, height: 0.75 });
	assert.deepEqual(adjust(CENTER, { dy: -5 }), { x: 0, y: 0.25, width: 1, height: 0.75 });
	// 잘리지 않는 방향으로는 움직일 곳이 없다
	assert.deepEqual(adjust(CENTER, { dx: 0.3 }), CENTER);
});

test('이미지와 칸의 비율이 같으면 확대하기 전에는 옮길 곳이 없다', () => {
	const whole = shownCrop(undefined, 16 / 9, 16 / 9);

	assert.deepEqual(adjustCrop(whole, { dx: 0.4, dy: -0.4 }, 16 / 9, 16 / 9), whole);
});

// ── 확대 ──

test('두 손가락으로 벌리면 확대한다: 손가락 사이에 있던 곳이 그 자리에 남는다', () => {
	// 칸의 왼쪽 위 1/4 지점을 중심으로 2배
	const zoomed = adjust(CENTER, { factor: 2, fx: 0.25, fy: 0.25 });

	close(zoomed.width, 0.5);
	close(zoomed.height, 0.375);
	// 원본에서 그 점: 확대 전과 후가 같다
	close(zoomed.x + 0.25 * zoomed.width, CENTER.x + 0.25 * CENTER.width, '가로');
	close(zoomed.y + 0.25 * zoomed.height, CENTER.y + 0.25 * CENTER.height, '세로');
});

test('중심을 주지 않으면 칸의 가운데를 중심으로 확대한다', () => {
	const zoomed = adjust(CENTER, { factor: 2 });

	close(zoomed.x + zoomed.width / 2, 0.5);
	close(zoomed.y + zoomed.height / 2, 0.5);
});

test('칸보다 작게 축소되지 않는다', () => {
	// 넣은 직후(칸을 꽉 채운 크기)에서 오므려도 그대로다
	assert.deepEqual(adjust(CENTER, { factor: 0.5 }), CENTER);
	// 확대했다가 아주 많이 오므려도 칸을 꽉 채운 크기에서 멈춘다
	const back = adjust(adjust(CENTER, { factor: 2, fx: 0.1, fy: 0.9 }), { factor: 0.01, fx: 0.1, fy: 0.9 });
	close(back.width, 1);
	close(back.height, 0.75);

	for (const [kind, slotRatio] of Object.entries(SLOT_RATIOS)) {
		for (const ratio of IMAGE_RATIOS) {
			const crop = adjustCrop(shownCrop(undefined, ratio, slotRatio), { factor: 0.2, dx: 0.3, dy: -0.3, fx: 0.9, fy: 0.1 }, ratio, slotRatio);
			const box = imageBox({ crop: storedCrop(crop) }, ratio, slotRatio);

			// 이미지 상자가 칸을 빈틈없이 덮는다
			assert.ok(box.x <= 1e-5 && box.y <= 1e-5 && box.x + box.width >= 1 - 1e-5 && box.y + box.height >= 1 - 1e-5, `${kind} ${ratio} ${JSON.stringify(box)}`);
		}
	}
});

test('확대는 칸을 꽉 채운 크기의 3배에서 멈춘다', () => {
	assert.equal(MAX_ZOOM, 3);

	const most = adjust(CENTER, { factor: 100 });
	close(most.width, 1 / 3);
	close(most.height, 0.25);
	// 한 번 더 벌려도 그대로다
	close(adjust(most, { factor: 2 }).width, 1 / 3);
	// 그 크기를 칸에 그리면 이미지 상자가 칸의 3배다
	close(imageBox({ crop: most }, RATIO, SLOT).width, 3);
});

test('확대한 뒤에는 잘리지 않던 방향으로도 옮길 수 있고, 끝에서 멈춘다', () => {
	const zoomed = adjust(CENTER, { factor: 2 });

	close(adjust(zoomed, { dx: 0.2 }).x, zoomed.x - 0.2 * 0.5);
	close(adjust(zoomed, { dx: 9 }).x, 0);
	close(adjust(zoomed, { dx: -9 }).x, 0.5);
});

test('이미 3배보다 크게 확대된 영역(다른 모양의 칸에서 만든 것)은 끌어도 크기가 그대로이고, 더 확대되지만 않는다', () => {
	// 16:9 칸에서 3배로 만든 영역을 사진+글 칸(8:9)에 그리면 4배다
	const deep = shownCrop({ x: 1 / 3, y: 0.375, width: 1 / 3, height: 0.25 }, RATIO, SLOT_RATIOS['photo-text']);
	const cover = coverCrop(RATIO, SLOT_RATIOS['photo-text']);
	assert.ok(cover.width / deep.width > MAX_ZOOM);

	const dragged = adjustCrop(deep, { dx: 0.1 }, RATIO, SLOT_RATIOS['photo-text']);
	close(dragged.width, deep.width, '끌어도 크기는 그대로');
	close(adjustCrop(deep, { factor: 2 }, RATIO, SLOT_RATIOS['photo-text']).width, deep.width, '더 확대되지 않는다');
	assert.ok(adjustCrop(deep, { factor: 0.5 }, RATIO, SLOT_RATIOS['photo-text']).width > deep.width, '축소는 된다');
});

test('배수가 숫자가 아니거나 0 이하면 크기를 바꾸지 않는다', () => {
	for (const factor of [0, -1, NaN, Infinity]) {
		assert.deepEqual(adjust(CENTER, { factor }), CENTER, String(factor));
	}
});

// ── 저장하는 값 ──

test('저장되는 좌표 형식이 기준점 버튼과 같다: 원본에 대한 0~1 비율 네 개, 소수 여섯 자리, 서버가 받는 범위', () => {
	const saved = storedCrop(adjustCrop(shownCrop(undefined, 3 / 2, 1), { factor: 1.7, dx: 0.123456789, dy: -0.2, fx: 0.3, fy: 0.6 }, 3 / 2, 1));

	assert.deepEqual(Object.keys(saved), ['x', 'y', 'width', 'height']);
	for (const value of Object.values(saved)) {
		assert.equal(value, Math.round(value * 1e6) / 1e6, String(value));
	}
	assert.ok(insideImage(saved), JSON.stringify(saved));
});

test('끝까지 끌면 기준점 버튼(위·아래)이 저장하던 값과 같다', () => {
	// 기준점 버튼이 4:3 사진, 16:9 칸에서 저장하던 값: 위 y=0, 아래 y=0.25
	assert.deepEqual(storedCrop(adjust(CENTER, { dy: 1 })), { x: 0, y: 0, width: 1, height: 0.75 });
	assert.deepEqual(storedCrop(adjust(CENTER, { dy: -1 })), { x: 0, y: 0.25, width: 1, height: 0.75 });
	// 4:3 사진, 정사각형 칸: 왼쪽 x=0, 오른쪽 x=0.25
	const square = shownCrop(undefined, RATIO, 1);
	assert.deepEqual(storedCrop(adjustCrop(square, { dx: 1 }, RATIO, 1)), { x: 0, y: 0, width: 0.75, height: 1 });
	assert.deepEqual(storedCrop(adjustCrop(square, { dx: -1 }, RATIO, 1)), { x: 0.25, y: 0, width: 0.75, height: 1 });
});

test('어떤 비율의 사진을 어느 칸에서 어떻게 끌고 벌려도 저장하는 영역은 원본 안에 있고 칸과 같은 비율이다', () => {
	const changes = [
		{ dx: 0.37, dy: -0.21 }, { dx: -4, dy: 4 }, { factor: 1.31, fx: 0, fy: 1 }, { factor: 7, fx: 1, fy: 0 },
		{ factor: 0.3 }, { factor: 2.2, dx: 0.5, dy: 0.5, fx: 0.2, fy: 0.8 }, { dx: 3, dy: 3 }, { factor: 1.0001, dx: -0.0001 },
	];
	for (let width = 300; width <= 6000; width += 173) {
		for (const slotRatio of Object.values(SLOT_RATIOS)) {
			const ratio = width / 1000;
			let crop = shownCrop(undefined, ratio, slotRatio);
			for (const change of changes) {
				crop = adjustCrop(crop, change, ratio, slotRatio);
				const saved = storedCrop(crop);

				assert.ok(insideImage(saved), `${width} ${slotRatio} ${JSON.stringify(saved)}`);
				assert.ok(Math.abs((saved.width * ratio) / saved.height - slotRatio) < 1e-4 * slotRatio / Math.min(saved.width, saved.height), `비율 ${width} ${slotRatio} ${JSON.stringify(saved)}`);
			}
		}
	}
});

test('입력을 바꾸지 않는다', () => {
	const crop = deepFreeze({ ...CENTER });

	adjust(crop, deepFreeze({ factor: 2, dx: 0.1, dy: 0.1, fx: 0.2, fy: 0.2 }));
	storedCrop(crop);
});

// ── 손가락의 움직임 → 조정 ──

// 미리보기 안의 칸: 화면의 (100, 200)에서 가로 200, 세로 100
const RECT = deepFreeze({ left: 100, top: 200, width: 200, height: 100 });

test('한 손가락: 움직인 거리를 칸의 크기에 대한 비율로 바꾼다', () => {
	assert.deepEqual(gestureOf([{ x: 150, y: 250 }], [{ x: 170, y: 240 }], RECT), { dx: 0.1, dy: -0.1, factor: 1, fx: 0.25, fy: 0.5 });
});

test('두 손가락: 가운데가 움직인 만큼 옮기고, 사이가 벌어진 만큼 확대하고, 움직이기 전의 가운데가 중심이다', () => {
	const before = [{ x: 150, y: 250 }, { x: 250, y: 250 }];
	const after = [{ x: 130, y: 260 }, { x: 290, y: 260 }];

	const gesture = gestureOf(before, after, RECT);

	close(gesture.factor, 1.6);
	close(gesture.dx, 0.05);
	close(gesture.dy, 0.1);
	close(gesture.fx, 0.5);
	close(gesture.fy, 0.5);
});

test('손가락이 칸 밖에 있으면(구성원 사진은 미리보기에서 작다) 칸의 가운데를 중심으로 확대한다', () => {
	const gesture = gestureOf([{ x: 10, y: 20 }, { x: 60, y: 20 }], [{ x: 0, y: 20 }, { x: 70, y: 20 }], RECT);

	assert.deepEqual([gesture.fx, gesture.fy], [0.5, 0.5]);
	close(gesture.factor, 1.4);
});

test('두 손가락이 거의 붙어 있으면 확대로 보지 않는다(거리가 조금만 달라져도 배수가 크게 뛴다)', () => {
	assert.equal(gestureOf([{ x: 150, y: 250 }, { x: 153, y: 250 }], [{ x: 150, y: 250 }, { x: 165, y: 250 }], RECT).factor, 1);
});

// ── 듣기 ──
// 가짜 화면: 패널(container) 안에 미리보기(surface)가 있고, 그 안의 칸(RECT)에 <img>가 있다.

function fakePanel({ movable = true } = {}) {
	const listeners = {};
	const painted = [];
	const img = { style: { setProperty: (name, value) => painted.push([name, value]) } };
	const slot = { getBoundingClientRect: () => RECT, querySelector: (selector) => (selector === 'img' ? img : null) };
	const captured = [];
	const surface = { setPointerCapture: (pointerId) => captured.push(pointerId) };
	const inside = { closest: (selector) => (movable && selector === '[data-crop-surface]' ? surface : null) };
	const outside = { closest: () => null };
	const container = {
		addEventListener: (type, listener) => {
			listeners[type] = listener;
		},
		querySelector: (selector) => (selector === '[data-crop-target]' ? slot : null),
	};
	const fire = (type, event) => listeners[type]?.({ preventDefault() {}, ...event });
	const pointer = (type, pointerId, x, y, extra = {}) => fire(type, { pointerId, clientX: x, clientY: y, isPrimary: pointerId === 1, pointerType: 'touch', button: 0, target: inside, ...extra });
	const key = (type, name, extra = {}) => fire(type, { key: name, target: inside, ...extra });
	return { container, pointer, key, fire, painted, captured, inside, outside };
}

function listen(panel, target = { crop: CENTER, ratio: RATIO, slotRatio: SLOT }) {
	const saved = [];
	onPhotoMove(panel.container, { current: () => target, save: (crop) => saved.push(crop) });
	return saved;
}

// 마지막으로 그린 이미지 상자
const lastBox = (panel) => Object.fromEntries(panel.painted.slice(-4));

test('끄는 동안에는 저장하지 않고 미리보기만 움직이고, 손가락을 뗐을 때 한 번 저장한다', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointermove', 1, 150, 255);
	panel.pointer('pointermove', 1, 150, 260);
	assert.deepEqual(saved, [], '끄는 동안에는 저장하지 않는다');
	// 칸 높이(100px)의 10%만큼 내려왔다: 가운데(-0.166667)에서 +0.1
	close(Number(lastBox(panel)['--image-y']), -0.066667);

	panel.pointer('pointerup', 1, 150, 260);
	assert.deepEqual(saved, [{ x: 0, y: 0.05, width: 1, height: 0.75 }]);
});

test('두 손가락으로 벌려 확대하고, 두 손가락을 모두 뗐을 때 한 번 저장한다', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointerdown', 2, 250, 250);
	panel.pointer('pointermove', 1, 100, 250);
	panel.pointer('pointermove', 2, 300, 250);
	panel.pointer('pointerup', 2, 300, 250);
	assert.deepEqual(saved, [], '한 손가락이 남아 있으면 아직 저장하지 않는다');
	panel.pointer('pointerup', 1, 100, 250);

	// 가운데(200, 250)를 중심으로 2배
	assert.deepEqual(saved, [{ x: 0.25, y: 0.3125, width: 0.5, height: 0.375 }]);
});

test('한 손가락을 뗀 뒤 남은 손가락으로 이어서 끌 수 있다(뗀 순간 사진이 튀지 않는다)', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointerdown', 2, 250, 250);
	panel.pointer('pointermove', 2, 350, 250);
	const before = lastBox(panel);
	panel.pointer('pointerup', 1, 150, 250);
	assert.deepEqual(lastBox(panel), before);
	panel.pointer('pointermove', 2, 350, 240);
	panel.pointer('pointerup', 2, 350, 240);

	assert.equal(saved.length, 1);
});

test('달라진 것이 없으면 저장하지 않는다(탭, 움직일 곳이 없는 방향)', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointerup', 1, 150, 250);
	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointermove', 1, 250, 250);
	panel.pointer('pointerup', 1, 250, 250);

	assert.deepEqual(saved, []);
});

test('브라우저가 동작을 가져가면(pointercancel) 저장하지 않고 미리보기를 되돌린다', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointerdown', 2, 250, 250);
	panel.pointer('pointermove', 1, 150, 290);
	panel.pointer('pointercancel', 1, 150, 290);
	close(Number(lastBox(panel)['--image-y']), -0.166667);
	// 남은 손가락이 움직이거나 떼어도 아무 일도 없다
	const count = panel.painted.length;
	panel.pointer('pointermove', 2, 250, 290);
	panel.pointer('pointerup', 2, 250, 290);

	assert.deepEqual(saved, []);
	assert.equal(panel.painted.length, count);
});

test('전체 보이기인 칸, 사진이 없는 칸, 아직 그릴 수 없는 사진은 끌 수 없다', () => {
	// 끌 수 없는 미리보기에는 표시(data-crop-surface)가 없다
	const still = fakePanel({ movable: false });
	const savedStill = listen(still);
	still.pointer('pointerdown', 1, 150, 250);
	still.pointer('pointermove', 1, 150, 290);
	still.pointer('pointerup', 1, 150, 290);
	assert.deepEqual([savedStill, still.painted], [[], []]);

	// 표시가 있어도 지금 칸을 옮길 수 없으면(current가 null) 듣지 않는다
	const gone = fakePanel();
	const savedGone = listen(gone, null);
	gone.pointer('pointerdown', 1, 150, 250);
	gone.pointer('pointermove', 1, 150, 290);
	gone.pointer('pointerup', 1, 150, 290);
	assert.deepEqual([savedGone, gone.painted], [[], []]);
});

test('미리보기 밖에서 시작한 움직임은 듣지 않는다', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250, { target: panel.outside });
	panel.pointer('pointermove', 1, 150, 290, { target: panel.outside });
	panel.pointer('pointerup', 1, 150, 290, { target: panel.outside });

	assert.deepEqual([saved, panel.painted], [[], []]);
});

test('세 번째 손가락은 세지 않는다', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointerdown', 2, 250, 250);
	panel.pointer('pointerdown', 3, 200, 290);
	const count = panel.painted.length;
	panel.pointer('pointermove', 3, 200, 200);
	assert.equal(panel.painted.length, count);
	panel.pointer('pointerup', 3, 200, 200);
	panel.pointer('pointerup', 2, 250, 250);
	panel.pointer('pointerup', 1, 150, 250);

	assert.deepEqual(saved, []);
});

test('마우스는 왼쪽 버튼으로 끌고, 미리보기 밖으로 나가도 끝까지 듣는다(포인터를 붙잡는다)', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250, { pointerType: 'mouse', button: 2 });
	panel.pointer('pointermove', 1, 150, 290, { pointerType: 'mouse' });
	panel.pointer('pointerup', 1, 150, 290, { pointerType: 'mouse' });
	assert.deepEqual([saved, panel.captured], [[], []]);

	// 버튼을 누르지 않고 지나가는 마우스는 듣지 않는다
	panel.pointer('pointermove', 1, 150, 200, { pointerType: 'mouse' });
	assert.deepEqual(panel.painted, []);

	panel.pointer('pointerdown', 1, 150, 250, { pointerType: 'mouse' });
	panel.pointer('pointermove', 1, 150, 260, { pointerType: 'mouse' });
	panel.pointer('pointerup', 1, 150, 260, { pointerType: 'mouse' });
	assert.equal(saved.length, 1);
	assert.deepEqual(panel.captured, [1]);
});

test('떼는 신호를 놓친 손가락이 남아 있어도, 새 첫 손가락이 닿으면 처음부터 다시 센다', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointermove', 1, 150, 290);
	// pointerup이 오지 않았다(다시 그려지는 사이에 놓침)
	panel.pointer('pointerdown', 1, 150, 250);
	panel.pointer('pointermove', 1, 150, 260);
	panel.pointer('pointerup', 1, 150, 260);

	// 두 번째 동작만 저장된다(칸 높이의 10%)
	assert.deepEqual(saved, [{ x: 0, y: 0.05, width: 1, height: 0.75 }]);
});

test('방향키와 +, -로도 옮기고 확대·축소하며, 키에서 손을 뗄 때 한 번 저장한다', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.key('keydown', 'ArrowDown');
	panel.key('keydown', 'ArrowDown'); // 누르고 있으면 되풀이된다
	assert.deepEqual(saved, []);
	panel.key('keyup', 'ArrowDown');
	close(saved[0].y, 0.125 - 2 * KEY_MOVE * 0.75);

	panel.key('keydown', '+');
	panel.key('keyup', '+');
	close(saved[1].width, 1 / KEY_ZOOM);
});

test('방향키는 사진을 그 방향으로 옮긴다(끄는 것과 같은 방향)', () => {
	const zoomed = adjust(CENTER, { factor: 2 });
	const moved = (name) => {
		const panel = fakePanel();
		const saved = listen(panel, { crop: zoomed, ratio: RATIO, slotRatio: SLOT });
		panel.key('keydown', name);
		panel.key('keyup', name);
		return saved[0];
	};

	// 사진이 오른쪽으로 가면 보일 영역은 왼쪽으로 간다
	assert.ok(moved('ArrowRight').x < zoomed.x);
	assert.ok(moved('ArrowLeft').x > zoomed.x);
	assert.ok(moved('ArrowDown').y < zoomed.y);
	assert.ok(moved('ArrowUp').y > zoomed.y);
	assert.ok(moved('-').width > zoomed.width);
	assert.ok(moved('=').width < zoomed.width);
});

test('쓰는 키만 가로채고(preventDefault), 다른 키와 조합 키는 그대로 둔다', () => {
	const panel = fakePanel();
	const saved = listen(panel);
	const prevented = [];
	const press = (name, extra = {}) => {
		panel.fire('keydown', { key: name, target: panel.inside, preventDefault: () => prevented.push(name), ...extra });
		panel.key('keyup', name, extra);
	};

	press('Tab');
	press('Enter');
	press('constructor');
	press('-', { ctrlKey: true }); // 브라우저의 화면 축소
	press('ArrowLeft', { metaKey: true }); // 브라우저의 뒤로 가기
	assert.deepEqual([saved, prevented], [[], []]);

	press('ArrowUp');
	assert.deepEqual(prevented, ['ArrowUp']);
	assert.equal(saved.length, 1);
});

test('키를 누른 채 포커스가 떠나면 그때 저장한다', () => {
	const panel = fakePanel();
	const saved = listen(panel);

	panel.key('keydown', 'ArrowUp');
	panel.fire('focusout', { target: panel.inside });
	assert.equal(saved.length, 1);
	panel.key('keyup', 'ArrowUp');

	assert.equal(saved.length, 1);
});
