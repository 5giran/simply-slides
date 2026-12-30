import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

import { emphasisPicker, repaintEmphasis } from '../../main/resources/static/js/emphasis-picker.js';
import { withEmphasis } from '../../main/resources/static/js/emphasis.js';
import { fakeDocument } from './support.js';

// Issue #110 완료 조건 (docs/acceptance.md 2절 "강조 고르기").
// 브라우저 없이, 듣는 함수만 기록하는 가짜 요소에 이벤트 모양의 값을 넣어 본다. 글자의 자리도 가짜다: 폭 10px, 줄 높이 20px.

const TEXT = '메모에서 발표까지 10분'; // 한 줄. 발표까지 = 5~9 → 가로 50~90px
const TOP = 100; // 줄은 화면의 세로 100~120px에 있다
const oneLine = [{ field: 'text', top: TOP, bottom: TOP + 20, letters: Array.from(TEXT, (_, index) => ({ index, left: index * 10, right: index * 10 + 10 })) }];

// 손잡이의 동그라미가 있는 자리. 시작은 줄 위로, 끝은 줄 아래로 나와 있다.
const START_KNOB = { x: 50, y: TOP - 6 };
const END_KNOB = { x: 90, y: TOP + 20 + 6 };

function fakePart() {
	return {
		hidden: true,
		attributes: {},
		properties: {},
		style: { setProperty(name, value) {
			this.owner.properties[name] = value;
		} },
		setAttribute(name, value) {
			this.attributes[name] = value;
		},
		getBoundingClientRect: () => ({ left: 0, top: 60, right: 390, bottom: 280, width: 390, height: 220 }),
		replaceChildren(...nodes) {
			this.children = nodes;
		},
		cloneNode: () => 'copy',
	};
}

/** 고르는 화면을 흉내 낸다. picked()가 지금 강조한 글이고, changes에는 바뀐 범위가 차례로 쌓인다. */
function open({ emphasis = { field: 'text', start: 5, end: 9 }, active = true, lines = oneLine } = {}) {
	const listeners = {};
	const parts = {};
	const screen = {
		changes: [], captured: [], moved: 0, active,
		now: { layout: 'STATEMENT', content: emphasis ? { text: TEXT, emphasis } : { text: TEXT } },
		part: (selector) => {
			if (!parts[selector]) {
				parts[selector] = fakePart();
				parts[selector].style.owner = parts[selector];
			}
			return parts[selector];
		},
		range: () => {
			const { start, end } = screen.now.content.emphasis ?? { start: 0, end: TEXT.length };
			return [start, end];
		},
		fire: (type, x, y, extra = {}) => {
			const event = {
				type, pointerId: 1, isPrimary: true, pointerType: 'touch', button: 0, clientX: x, clientY: y, cancelable: true, touches: [{}],
				target: { closest: () => null }, prevented: false, preventDefault() {
					this.prevented = true;
				}, ...extra,
			};
			(listeners[type] ?? []).forEach((listener) => listener(event));
			return event;
		},
	};
	const container = {
		addEventListener: (type, listener) => (listeners[type] ??= []).push(listener),
		setPointerCapture: (id) => screen.captured.push(id),
		getBoundingClientRect: () => ({ left: 0, top: 0, right: 390, bottom: 800 }),
		querySelector: screen.part,
	};
	screen.picker = emphasisPicker(container, {
		picking: () => (screen.active ? screen.now : null),
		change: (range) => {
			screen.changes.push(range);
			screen.now = { ...screen.now, content: withEmphasis('STATEMENT', screen.now.content, range) };
		},
		moved: () => {
			screen.moved += 1;
		},
		measure: () => lines,
	});
	return screen;
}

test('단어를 누르면 강조가 그 단어로 옮겨 간다', () => {
	const screen = open();

	screen.fire('pointerdown', 12, 110);
	screen.fire('pointerup', 12, 110);
	assert.deepEqual(screen.range(), [0, 4]);
	assert.equal(screen.moved, 1);

	// 띄어쓰기 자리(9번째 글자)를 누르면 앞 단어 하나다
	const spaced = open({ emphasis: { field: 'text', start: 0, end: 4 } });
	spaced.fire('pointerdown', 95, 110);
	spaced.fire('pointerup', 95, 110);
	assert.deepEqual(spaced.range(), [5, 9]);
});

test('글에서 멀리 떨어진 곳이나 버튼을 누르면 강조가 그대로다', () => {
	const screen = open({ emphasis: { field: 'text', start: 0, end: 4 } });

	screen.fire('pointerdown', 130 + 25, 110);
	screen.fire('pointerup', 130 + 25, 110);
	const button = { closest: (selector) => (selector.includes('button') ? {} : null) };
	screen.fire('pointerdown', 65, 110, { target: button });
	screen.fire('pointerup', 65, 110, { target: button });

	assert.deepEqual(screen.changes, []);
	assert.deepEqual(screen.captured, []);
});

test('손잡이를 끌면 범위가 바뀌고, 손가락과 글자의 거리를 지킨다', () => {
	const screen = open();
	const y = END_KNOB.y + 20; // 손잡이에서 아래로 20px 떨어진 곳을 잡는다

	screen.fire('pointerdown', END_KNOB.x, y);
	screen.fire('pointermove', END_KNOB.x - 10, y);
	assert.deepEqual(screen.range(), [5, 8], '가로로 10px 줄이면 한 글자만 준다');

	screen.fire('pointerup', END_KNOB.x - 10, y);
	assert.deepEqual(screen.range(), [5, 8]);
	assert.deepEqual(screen.captured, [1]);
	assert.equal(screen.moved, 0, '손잡이로 맞춘 것은 옮긴 것이 아니다');
});

test('시작 손잡이는 앞쪽 끝을 옮긴다', () => {
	const screen = open();

	screen.fire('pointerdown', START_KNOB.x, START_KNOB.y - 10);
	screen.fire('pointermove', START_KNOB.x + 20, START_KNOB.y - 10);
	assert.deepEqual(screen.range(), [7, 9]);
});

test('손잡이에서 32px 넘게 떨어지면 손잡이를 잡은 것이 아니다', () => {
	const near = open();
	near.fire('pointerdown', END_KNOB.x, END_KNOB.y + 32);
	near.fire('pointermove', END_KNOB.x - 10, END_KNOB.y + 32);
	assert.deepEqual(near.range(), [5, 8]);

	const far = open();
	far.fire('pointerdown', END_KNOB.x, END_KNOB.y + 33);
	far.fire('pointermove', END_KNOB.x - 10, END_KNOB.y + 33);
	assert.deepEqual(far.changes, []);
});

test('손잡이 가까이에 있는 옆 단어를 끌지 않고 누르면 그 단어로 옮겨 간다', () => {
	const screen = open();

	screen.fire('pointerdown', 105, 105); // "10분"의 첫 글자. 끝 손잡이에서 26px
	screen.fire('pointerup', 105, 105);
	assert.deepEqual(screen.range(), [10, 13]);

	// 손잡이를 만지기만 하고 뗀 것은 누른 것이 아니다
	const touched = open();
	touched.fire('pointerdown', END_KNOB.x + 12, END_KNOB.y - 8);
	touched.fire('pointerup', END_KNOB.x + 12, END_KNOB.y - 8);
	assert.deepEqual(touched.changes, []);
});

test('글 전체가 칠해진 처음 화면에서 첫 단어와 끝 단어를 눌러도 그 단어로 옮겨 간다', () => {
	// 가로 0~130px의 글 전체. 손잡이는 (0, 94)와 (130, 126)에 있다. 두 단어의 글자는 모두 손잡이에서 32px 안팎이다.
	for (const [x, expected] of [[15, [0, 4]], [25, [0, 4]], [105, [10, 13]], [115, [10, 13]]]) {
		const screen = open({ emphasis: null });
		screen.fire('pointerdown', x, 110);
		screen.fire('pointerup', x, 110);
		assert.deepEqual(screen.range(), expected, `${x}px`);
	}

	// 두 단어를 칠한 뒤에 그 안의 한 단어를 눌러도 같다
	const inside = open({ emphasis: { field: 'text', start: 5, end: 13 } });
	inside.fire('pointerdown', 115, 110);
	inside.fire('pointerup', 115, 110);
	assert.deepEqual(inside.range(), [10, 13]);
});

test('길게 누른 손가락을 떼지 않고 그으면 단어씩 넓어진다', () => {
	const screen = open({ emphasis: null });

	screen.picker.hold({ pointerId: 1, x: 65, y: 110 });
	assert.deepEqual(screen.range(), [5, 9]);
	assert.deepEqual(screen.captured, [1]);

	screen.fire('pointermove', 70, 110);
	assert.deepEqual(screen.range(), [5, 9], '10px보다 적게 움직인 것은 긋기가 아니다');
	screen.fire('pointermove', 112, 110);
	assert.deepEqual(screen.range(), [5, 13]);
	screen.fire('pointermove', 20, 110);
	assert.deepEqual(screen.range(), [0, 9], '누른 단어는 늘 들어 있다');
	screen.fire('pointerup', 20, 110);
	assert.deepEqual(screen.range(), [0, 9]);
	assert.equal(screen.moved, 1);

	screen.fire('pointermove', 112, 110);
	assert.deepEqual(screen.range(), [0, 9], '뗀 뒤에는 따라가지 않는다');
});

test('마우스 오른쪽 버튼(손가락이 없음)은 단어만 옮기고 끌지 않는다', () => {
	const screen = open();

	screen.picker.hold({ pointerId: null, x: 12, y: 110 });
	screen.fire('pointermove', 112, 110);

	assert.deepEqual(screen.range(), [0, 4]);
	assert.deepEqual(screen.captured, []);
	assert.equal(screen.moved, 1);
});

test('브라우저가 동작을 가져가면(pointercancel) 끌기 전의 범위로 되돌린다', () => {
	const knob = open();
	knob.fire('pointerdown', END_KNOB.x, END_KNOB.y);
	knob.fire('pointermove', END_KNOB.x - 20, END_KNOB.y);
	knob.fire('pointercancel', END_KNOB.x - 20, END_KNOB.y);
	assert.deepEqual(knob.range(), [5, 9]);

	const held = open({ emphasis: null });
	held.picker.hold({ pointerId: 1, x: 65, y: 110 });
	held.fire('pointercancel', 65, 110);
	assert.deepEqual(held.now.content, { text: TEXT });
	assert.equal(held.moved, 0);
});

test('cancel은 끌던 것을 놓고 범위는 그대로 둔다', () => {
	const screen = open();

	screen.fire('pointerdown', END_KNOB.x, END_KNOB.y);
	screen.fire('pointermove', END_KNOB.x - 10, END_KNOB.y);
	screen.picker.cancel();
	screen.fire('pointermove', END_KNOB.x - 30, END_KNOB.y);
	screen.fire('pointerup', END_KNOB.x - 30, END_KNOB.y);

	assert.deepEqual(screen.range(), [5, 8]);
});

test('고르는 중이 아니면 아무것도 듣지 않는다', () => {
	const screen = open({ active: false });

	const down = screen.fire('pointerdown', 12, 110);
	screen.fire('pointerup', 12, 110);
	const touch = screen.fire('touchmove', 12, 110);
	screen.fire('keydown', 0, 0, { key: 'ArrowLeft', target: { closest: () => ({ dataset: { knob: 'end' } }) } });
	screen.picker.hold({ pointerId: 1, x: 12, y: 110 });
	screen.picker.place();

	assert.deepEqual(screen.changes, []);
	assert.equal(down.prevented || touch.prevented, false);
	assert.equal(screen.part('[data-knob="end"]').hidden, true);
});

test('둘째 손가락은 듣지 않는다', () => {
	const screen = open();

	screen.fire('pointerdown', END_KNOB.x, END_KNOB.y);
	screen.fire('pointerdown', 12, 110, { pointerId: 2, isPrimary: false });
	screen.fire('pointermove', 12, 110, { pointerId: 2, isPrimary: false });
	screen.fire('pointerup', 12, 110, { pointerId: 2, isPrimary: false });
	assert.deepEqual(screen.changes, []);

	screen.fire('pointermove', END_KNOB.x - 10, END_KNOB.y);
	assert.deepEqual(screen.range(), [5, 8]);
});

test('긋는 동안에만 브라우저의 스크롤을 막는다', () => {
	const screen = open();

	assert.equal(screen.fire('touchmove', 0, 0).prevented, false);
	screen.fire('pointerdown', END_KNOB.x, END_KNOB.y);
	assert.equal(screen.fire('touchmove', 0, 0).prevented, true);
	screen.fire('pointerup', END_KNOB.x, END_KNOB.y);
	assert.equal(screen.fire('touchmove', 0, 0).prevented, false);
});

test('두 손가락으로 벌리는 동작은 막지 않는다(확대한 화면에서 [완료]로 돌아갈 수 있어야 한다)', () => {
	const screen = open();

	screen.fire('pointerdown', 12, 110);
	assert.equal(screen.fire('touchmove', 12, 110, { touches: [{}, {}] }).prevented, false);
	assert.equal(screen.fire('touchmove', 12, 110, { touches: [{}] }).prevented, true);

	const css = readFileSync(new URL('../../main/resources/static/css/app.css', import.meta.url), 'utf8');
	assert.match(css, /\.is-picking,\n\.is-picking \.stage \{\n\ttouch-action: pinch-zoom;\n\}/);
});

test('방향키는 한 글자, Shift와 함께면 단어씩 손잡이를 옮긴다', () => {
	const screen = open();
	const press = (knob, key, shiftKey = false) => screen.fire('keydown', 0, 0, { key, shiftKey, target: { closest: () => ({ dataset: { knob } }) } });

	assert.equal(press('end', 'ArrowLeft').prevented, true);
	assert.deepEqual(screen.range(), [5, 8]);
	press('start', 'ArrowRight');
	assert.deepEqual(screen.range(), [6, 8]);
	press('end', 'ArrowRight', true);
	assert.deepEqual(screen.range(), [6, 9]);
	press('start', 'ArrowLeft', true);
	assert.deepEqual(screen.range(), [5, 9]);
	assert.equal(press('end', 'Tab').prevented, false);
});

test('손잡이는 강조의 양 끝에 놓이고, 읽기 프로그램에 자리와 강조한 글을 알린다', () => {
	const screen = open();
	const start = screen.part('[data-knob="start"]');
	const end = screen.part('[data-knob="end"]');

	screen.picker.place();

	assert.equal(start.hidden, false);
	assert.deepEqual(start.properties, { '--knob-x': '50', '--knob-y': '40', '--knob-height': '20' });
	assert.deepEqual(end.properties, { '--knob-x': '90', '--knob-y': '40', '--knob-height': '20' });
	assert.deepEqual(start.attributes, { 'aria-valuemin': '0', 'aria-valuemax': '8', 'aria-valuenow': '5', 'aria-valuetext': '발표까지' });
	assert.deepEqual(end.attributes, { 'aria-valuemin': '6', 'aria-valuemax': '13', 'aria-valuenow': '9', 'aria-valuetext': '발표까지' });
});

test('돋보기는 작은 글자에서 손잡이를 잡는 동안만 뜨고, 화면 밖으로 나가지 않는다', () => {
	const small = open({ emphasis: { field: 'text', start: 0, end: 4 } });
	const loupe = small.part('.loupe');
	small.fire('pointerdown', 0, TOP - 6);
	assert.equal(loupe.hidden, false);
	assert.equal(loupe.properties['--loupe-x'], '8', '왼쪽 끝의 글자에서도 화면 안이다');
	assert.deepEqual(small.part('.loupe__view').children, ['copy']);
	small.fire('pointerup', 0, TOP - 6);
	assert.equal(loupe.hidden, true);

	const big = open({ lines: [{ ...oneLine[0], bottom: TOP + 31 }] });
	big.part('.loupe').hidden = true;
	big.fire('pointerdown', END_KNOB.x, TOP + 37);
	assert.equal(big.part('.loupe').hidden, true);
});

test('강조를 다시 칠할 때 칸은 그대로 두고 칸의 자식만 바꾼다', () => {
	const slot = { dataset: { emphasis: 'text' }, replaceChildren(...nodes) {
		this.nodes = nodes;
	} };
	globalThis.document = fakeDocument();
	try {
		repaintEmphasis({ querySelectorAll: () => [slot] }, 'STATEMENT', { text: TEXT, emphasis: { field: 'text', start: 5, end: 9 } });
	}
	finally {
		delete globalThis.document;
	}
	assert.deepEqual(slot.nodes.map((node) => node.textNode ?? node.childNodes[0].textNode), ['메모에서 ', '발표까지', ' 10분']);
	assert.equal(slot.nodes[1].attributes.class, 'mark mark--part');
});
