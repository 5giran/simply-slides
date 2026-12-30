// 강조를 고르는 화면의 손: 글자의 자리를 재고, 포인터와 키보드를 듣고, 손잡이와 돋보기를 놓는다(docs/spec.md "화면"의 강조 고르기).
// 계산은 emphasis-drag.js, 값의 규칙은 emphasis.js에 있다. 고른 범위를 어디에 두고 언제 저장할지는 edit.js가 정한다.
//
// 고르는 동안 슬라이드의 칸을 새로 만들지 않는다. 길게 누른 손가락이 닿아 있는 요소가 사라지면 iPhone은 그 손가락의
// 움직임을 더 보내지 않아서 이어서 그을 수 없다. 그래서 칠을 옮길 때 칸의 자식만 바꾸고(repaintEmphasis),
// 형광펜은 누르기를 받지 않는다(app.css). 손가락이 닿은 요소는 언제나 칸이다.

import { setCssVariables, toDom } from './dom.js';
import { boundaryAt, follow, fromRange, keepLine, letterAt, splitLetters, startDrag, stepEdge, toRange, wordAt } from './emphasis-drag.js';
import { emphasisOf, emphasizedText } from './emphasis.js';
import { markedText } from './slide-render.js';

const GRAB_PX = 32; // 손잡이 둘레에서 잡히는 거리
const DOT_PX = 16; // 손잡이의 동그라미를 만진 것으로 보는 거리
const DOT_OFFSET_PX = 6; // 동그라미의 가운데가 줄에서 떨어진 거리(app.css .knob)
const TOUCH_PX = 24; // 글자를 누른 것으로 보는 거리
const MOVE_PX = 10; // 누르기가 아니라 긋기로 보는 움직임

const LOUPE_MAX_LINE_PX = 30; // 줄이 이보다 높으면 글자가 이미 커서 돋보기를 띄우지 않는다
const LOUPE_ZOOM = 2; // app.css .loupe .slide의 scale과 같은 값
// app.css .loupe의 크기와 같은 값
const LOUPE_WIDTH = 180;
const LOUPE_HEIGHT = 56;
const LOUPE_BORDER = 1;
const LOUPE_GAP = 26; // 고치는 줄과의 거리. 시작 손잡이의 동그라미를 가리지 않는다
const SCREEN_MARGIN = 8;

// 보고 있는 장. 넘기는 동안에는 덮이는 장이 함께 있고, 새 장이 마지막이다(slide-turn.js replaceSlide).
const SLIDE = '.stage__slide > .slide:last-child';
const SLOTS = `${SLIDE} [data-emphasis]`;

const SIDES = ['start', 'end'];
const middleOf = (line) => (line.top + line.bottom) / 2;

/**
 * 강조를 고르는 동안의 포인터와 키보드를 듣는다. container는 화면을 다시 그려도 남아 있는 바깥 요소다.
 *
 * @param options.picking () => { layout, content } | null(고르는 중이 아님. 아무것도 듣지 않는다)
 * @param options.change ({ field, start, end }) => 범위가 바뀔 때마다(UTF-16). 받은 쪽이 내용을 바꾸고 다시 칠한다
 * @param options.moved () => 단어를 눌러 강조를 옮긴 손가락을 뗐을 때
 * @param options.measure (container) => 글자의 자리. 테스트에서는 가짜를 넣는다
 * @returns
 *   - place(): 손잡이를 지금 강조에 맞춘다. 고르는 중이 아니면 숨긴다
 *   - hold(press): 길게 누른 자리의 단어로 옮기고, 떼지 않은 손가락을 이어서 듣는다(ui.js onLongPress의 press)
 *   - cancel(): 끌던 것을 놓는다. 범위는 그대로다
 */
export function emphasisPicker(container, { picking, change, moved = () => {}, measure = measureLines }) {
	// 끌고 있는 것. 없으면 null
	// - 손잡이: { knob: 'start' | 'end', line, steps, dx, dy, word }. steps는 emphasis-drag.js의 끌기 상태, word는 끌지 않고 뗐을 때 옮겨 갈 단어
	// - 단어: { word, held }. held는 길게 눌러 이미 그 단어로 옮겼는가
	// 함께: { pointerId, x, y, field, letters, before, dragged }. before는 끌기 전의 강조(pointercancel이면 되돌린다)
	let drag = null;

	// 지금 강조를 글자 단위로. 고르는 중이 아니면 null
	function current() {
		const now = picking();
		if (now === null) {
			return null;
		}
		const emphasis = emphasisOf(now.layout, now.content);
		const letters = splitLetters(now.content[emphasis.field] ?? '');
		return { ...now, emphasis, field: emphasis.field, letters, range: fromRange(letters, emphasis) };
	}

	function pick(field, letters, range) {
		change({ field, ...toRange(letters, range) });
		place();
	}

	// 강조의 한쪽 끝이 화면 어디인가: { side, x, line }. 보이는 글자가 없으면 null
	function edgeOf(side, { field, range }, lines) {
		const index = side === 'start' ? range.start : range.end - 1;
		for (const line of lines) {
			const letter = line.field === field && line.letters.find((candidate) => candidate.index === index);
			if (letter) {
				return { side, line, x: side === 'start' ? letter.left : letter.right };
			}
		}
		return null;
	}

	function place() {
		const now = current();
		const lines = now === null ? [] : measure(container);
		for (const side of SIDES) {
			const knob = container.querySelector(`[data-knob="${side}"]`);
			if (!knob) {
				continue; // 한 장 편집이 아닌 화면
			}
			const edge = now && edgeOf(side, now, lines);
			knob.hidden = !edge;
			if (edge) {
				placeKnob(knob, edge, now);
			}
		}
	}

	function placeKnob(knob, { side, x, line }, { layout, content, letters, range }) {
		const board = container.querySelector('.stage__board').getBoundingClientRect();
		setCssVariables(knob, { '--knob-x': x - board.left, '--knob-y': line.top - board.top, '--knob-height': line.bottom - line.top });
		const [min, max] = side === 'start' ? [0, range.end - 1] : [range.start + 1, letters.length];
		knob.setAttribute('aria-valuemin', String(min));
		knob.setAttribute('aria-valuemax', String(max));
		knob.setAttribute('aria-valuenow', String(range[side]));
		knob.setAttribute('aria-valuetext', emphasizedText(layout, content));
	}

	// 누른 자리의 글자가 든 단어: { field, letters, start, end }. 글자에서 reach보다 멀면 null
	function wordNear(lines, { content }, x, y, reach) {
		const hit = letterAt(lines, x, y, reach);
		if (hit === null) {
			return null;
		}
		const { field } = hit.line;
		const letters = splitLetters(content[field]);
		const word = wordAt(letters, hit.index);
		return word && { field, letters, ...word };
	}

	function grabKnob(lines, now, x, y) {
		const knobs = SIDES.map((side) => edgeOf(side, now, lines)).filter(Boolean).map((edge) => {
			const dotY = edge.side === 'start' ? edge.line.top - DOT_OFFSET_PX : edge.line.bottom + DOT_OFFSET_PX;
			return { ...edge, far: Math.hypot(x - edge.x, y - dotY) };
		}).sort((a, b) => a.far - b.far);
		const [near] = knobs;
		if (!near || near.far > GRAB_PX) {
			return null;
		}
		// 글자가 작으면 손잡이 둘레에 단어가 들어온다. 처음에는 글 전체가 칠해져 있어서 첫 단어와 끝 단어가 늘 그렇다.
		// 단어를 바로 누르고 끌지 않았으면 그 단어를 고른 것으로 본다.
		const pressed = near.far > DOT_PX ? wordNear(lines, now, x, y, 0) : null;
		return {
			knob: near.side,
			line: near.line,
			steps: startDrag(now.letters, near.side, now.range),
			// 손가락과 글자의 거리를 끝까지 지킨다. 손가락이 글자를 가리지 않는다.
			dx: near.x - x,
			dy: middleOf(near.line) - y,
			word: pressed && !sameRange(pressed, now.range) ? pressed : null,
		};
	}

	function begin(grabbed, now, { pointerId, x, y }) {
		drag = { field: now.field, letters: now.letters, ...grabbed, pointerId, x, y, before: now.emphasis, dragged: false };
		container.setPointerCapture(pointerId);
	}

	function hold({ pointerId, x, y }) {
		const now = current();
		const word = now && wordNear(measure(container), now, x, y, TOUCH_PX);
		if (!word) {
			return;
		}
		pick(word.field, word.letters, word);
		if (pointerId === null) {
			moved();
			return;
		}
		begin({ word, held: true }, now, { pointerId, x, y });
	}

	function dragKnob(event) {
		const x = event.clientX + drag.dx;
		const y = event.clientY + drag.dy;
		const lines = measure(container).filter((line) => line.field === drag.field);
		// 칠을 바꾸면 글자가 조금 움직일 수 있다. 잡고 있던 줄을 방금 잰 줄에서 다시 찾은 뒤에 견준다.
		const here = letterAt(lines, x, middleOf(drag.line));
		if (here === null) {
			return;
		}
		drag.line = keepLine(lines, here.line, y);
		const before = drag.steps.range;
		drag.steps = follow(drag.steps, boundaryAt(drag.line, x));
		const { range } = drag.steps;
		if (range.start !== before.start || range.end !== before.end) {
			pick(drag.field, drag.letters, range);
		}
		showLoupe();
	}

	function dragWord(event) {
		const { word } = drag;
		const lines = measure(container).filter((line) => line.field === word.field);
		const to = wordNear(lines, current(), event.clientX, event.clientY, Infinity);
		if (to) {
			pick(word.field, word.letters, { start: Math.min(word.start, to.start), end: Math.max(word.end, to.end) });
		}
	}

	// 돋보기: 손잡이를 잡는 동안만, 고치는 줄의 바로 위에. 슬라이드를 그대로 복사해 키운 것이다.
	function showLoupe() {
		const now = current();
		const edge = edgeOf(drag.knob, now, measure(container));
		const loupe = container.querySelector('.loupe');
		loupe.hidden = edge === null || edge.line.bottom - edge.line.top > LOUPE_MAX_LINE_PX;
		if (loupe.hidden) {
			return;
		}
		const board = container.querySelector('.stage__board').getBoundingClientRect();
		const screen = container.getBoundingClientRect();
		const left = Math.max(screen.left + SCREEN_MARGIN, Math.min(edge.x - LOUPE_WIDTH / 2, screen.right - LOUPE_WIDTH - SCREEN_MARGIN));
		const top = Math.max(SCREEN_MARGIN, edge.line.top - LOUPE_GAP - LOUPE_HEIGHT);
		setCssVariables(loupe, {
			'--loupe-x': left - board.left,
			'--loupe-y': top - board.top,
			'--loupe-shift-x': LOUPE_WIDTH / 2 - LOUPE_BORDER - (edge.x - board.left) * LOUPE_ZOOM,
			'--loupe-shift-y': LOUPE_HEIGHT / 2 - LOUPE_BORDER - (middleOf(edge.line) - board.top) * LOUPE_ZOOM,
		});
		container.querySelector('.loupe__view').replaceChildren(container.querySelector(SLIDE).cloneNode(true));
	}

	function cancel() {
		drag = null;
		const loupe = container.querySelector('.loupe');
		if (loupe) {
			loupe.hidden = true;
		}
	}

	container.addEventListener('pointerdown', (event) => {
		if (drag !== null || !event.isPrimary || event.button > 0 || event.target.closest('button, a')) {
			return;
		}
		const now = current();
		if (now === null) {
			return;
		}
		event.preventDefault();
		const { clientX: x, clientY: y, pointerId } = event;
		const lines = measure(container);
		const knob = grabKnob(lines, now, x, y);
		const word = knob ? null : wordNear(lines, now, x, y, TOUCH_PX);
		if (!knob && !word) {
			return;
		}
		begin(knob ?? { word, held: false }, now, { pointerId, x, y });
		if (knob) {
			showLoupe();
		}
	});

	container.addEventListener('pointermove', (event) => {
		if (drag?.pointerId !== event.pointerId) {
			return;
		}
		drag.dragged ||= Math.hypot(event.clientX - drag.x, event.clientY - drag.y) >= MOVE_PX;
		if (drag.knob) {
			dragKnob(event);
		}
		else if (drag.dragged) {
			dragWord(event);
		}
	});

	container.addEventListener('pointerup', (event) => {
		if (drag?.pointerId !== event.pointerId) {
			return;
		}
		const { knob, word, held, dragged, steps, letters, before } = drag;
		cancel();
		const adjusted = knob && (dragged || !sameRange(steps.range, fromRange(letters, before)));
		if (!word || adjusted) {
			return;
		}
		if (!held && !dragged) {
			pick(word.field, word.letters, word);
		}
		moved();
	});

	container.addEventListener('pointercancel', (event) => {
		if (drag?.pointerId !== event.pointerId) {
			return;
		}
		const { before } = drag;
		cancel();
		change({ field: before.field, start: before.start, end: before.end });
		place();
	});

	// 긋는 동안에는 브라우저가 그 움직임을 스크롤로 가져가지 않게 한다. 길게 누른 손가락은 누르는 순간에
	// 스크롤이 허락된 자리(touch-action: pan-y)였으므로 CSS만으로는 막을 수 없다. 두 손가락 확대는 막지 않는다(app.css .is-picking).
	container.addEventListener('touchmove', (event) => {
		if (drag !== null && event.cancelable && event.touches.length === 1) {
			event.preventDefault();
		}
	}, { passive: false });

	container.addEventListener('keydown', (event) => {
		const side = event.target.closest('[data-knob]')?.dataset.knob;
		const direction = { ArrowLeft: -1, ArrowRight: 1 }[event.key];
		const now = side && direction ? current() : null;
		if (now === null) {
			return;
		}
		event.preventDefault();
		pick(now.field, now.letters, stepEdge(now.letters, side, now.range, direction, event.shiftKey));
	});

	return { place, hold, cancel };
}

const sameRange = (a, b) => a.start === b.start && a.end === b.end;

/**
 * 보고 있는 장에서 강조를 고를 수 있는 칸의 글자가 화면 어디에 있는지 잰다.
 *
 * @returns 화면에 보이는 줄들. [{ field, top, bottom, letters: [{ index, left, right }] }](emphasis-drag.js). 줄바꿈처럼 폭이 없는 글자는 없다
 */
export function measureLines(container) {
	const lines = [];
	const range = document.createRange();
	for (const slot of container.querySelectorAll(SLOTS)) {
		const nodes = textNodes(slot);
		let line = null;
		let offset = 0;
		splitLetters(slot.textContent).forEach((letter, index) => {
			range.setStart(...pointIn(nodes, offset));
			offset += letter.length;
			range.setEnd(...pointIn(nodes, offset, true));
			const box = range.getBoundingClientRect();
			if (box.width === 0 || letter === '\n') {
				return;
			}
			if (line === null || box.top > line.top + box.height / 2) {
				line = { field: slot.dataset.emphasis, top: box.top, bottom: box.bottom, letters: [] };
				lines.push(line);
			}
			line.letters.push({ index, left: box.left, right: box.right });
		});
	}
	return lines;
}

// 칸의 글자는 문자열이거나, 문자열을 하나 담은 형광펜(slide-render.js markedText)이다.
function textNodes(slot) {
	return [...slot.childNodes].map((node) => (node.nodeType === Node.TEXT_NODE ? node : node.firstChild));
}

// 칸의 글에서 offset번째 자리 → [텍스트 노드, 그 안의 자리]. 두 노드의 경계는 atEnd면 앞 노드의 끝, 아니면 뒤 노드의 시작이다.
function pointIn(nodes, offset, atEnd = false) {
	let rest = offset;
	for (const node of nodes) {
		if (rest < node.length || (atEnd && rest === node.length)) {
			return [node, rest];
		}
		rest -= node.length;
	}
	return [nodes.at(-1), nodes.at(-1).length];
}

/** 보고 있는 장의 강조를 이 내용대로 다시 칠한다. 칸은 그대로 두고 칸의 자식만 바꾼다. */
export function repaintEmphasis(container, layout, content) {
	const emphasis = emphasisOf(layout, content);
	for (const slot of container.querySelectorAll(SLOTS)) {
		const field = slot.dataset.emphasis;
		slot.replaceChildren(...markedText(content[field], emphasis.field === field ? emphasis : null).map((node) => toDom(node)));
	}
}
