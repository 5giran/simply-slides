// 강조를 고르는 손가락의 계산: 누른 자리의 단어 찾기, 손잡이가 손가락을 따라가는 규칙(docs/spec.md "화면"의 강조 고르기).
// 순수 함수다. 글자의 자리는 값(line)으로 받으므로 DOM 없이 테스트한다. 자리를 재는 일은 emphasis-picker.js가 한다.
// 여기의 index, start, end는 모두 "보이는 글자" 단위다. 그림 글자 하나가 1이다. 저장하는 단위(UTF-16)로는 toRange로만 바꾼다.

// 줄 높이의 이만큼을 넘게 벗어났을 때만 옆 줄로 옮긴다. 손이 떨려도 줄이 튀지 않는다.
const LINE_SLACK = 0.35;
// 새 단어는 이만큼의 글자를 지나야 넓어진다. 살짝 넘은 것으로 단어가 통째로 들어오지 않는다.
const WORD_ENTRY = 2;

const isSpace = (letter) => letter.trim() === '';

// ── 글자와 단어 ──

/** 글을 보이는 글자로 나눈다. 여러 부호가 합쳐진 그림 글자도 한 글자다. */
export function splitLetters(text) {
	if (typeof Intl.Segmenter !== 'function') {
		return [...text];
	}
	return Array.from(new Intl.Segmenter('ko', { granularity: 'grapheme' }).segment(text), ({ segment }) => segment);
}

/** 글자 단위의 범위 → UTF-16 범위. */
export function toRange(letters, { start, end }) {
	const offset = (index) => letters.slice(0, index).join('').length;
	return { start: offset(start), end: offset(end) };
}

/** UTF-16 범위 → 글자 단위의 범위. 글자의 가운데를 가리키면 그 글자를 모두 담는다. */
export function fromRange(letters, { start, end }) {
	const range = { start: 0, end: letters.length };
	let offset = 0;
	letters.forEach((letter, index) => {
		if (offset <= start) {
			range.start = index;
		}
		if (offset < end) {
			range.end = index + 1;
		}
		offset += letter.length;
	});
	return range;
}

/** 이 글자가 든 단어. 빈칸이면 앞 단어, 앞에 단어가 없으면 뒤 단어다. 단어가 하나도 없으면 null. */
export function wordAt(letters, index) {
	let at = index;
	while (at >= 0 && isSpace(letters[at])) {
		at -= 1;
	}
	if (at < 0) {
		at = letters.findIndex((letter) => !isSpace(letter));
	}
	return at === -1 ? null : { start: wordStart(letters, at + 1), end: wordEnd(letters, at) };
}

/** index부터 이어지는 단어의 끝. index가 빈칸이면 index 자신. */
function wordEnd(letters, index) {
	let end = index;
	while (end < letters.length && !isSpace(letters[end])) {
		end += 1;
	}
	return end;
}

/** index 바로 앞 글자가 든 단어의 시작. 바로 앞이 빈칸이면 index 자신. */
function wordStart(letters, index) {
	let start = index;
	while (start > 0 && !isSpace(letters[start - 1])) {
		start -= 1;
	}
	return start;
}

function backOverSpaces(letters, index) {
	let at = index;
	while (at > 0 && isSpace(letters[at - 1])) {
		at -= 1;
	}
	return at;
}

// ── 화면의 자리 ── line = { field, top, bottom, letters: [{ index, left, right }] }. 화면에 보이는 한 줄이다.

const gap = (value, low, high) => Math.max(low - value, 0, value - high);
const closest = (list, distance) => list.reduce((best, item) => (distance(item) < distance(best) ? item : best));
const lineAt = (lines, y) => closest(lines, (line) => gap(y, line.top, line.bottom));

/** 누른 자리의 글자 { line, index }. 줄을 먼저 고르고 그 줄에서 가까운 글자를 고른다. 가로나 세로로 reach(px)보다 멀면 null. */
export function letterAt(lines, x, y, reach = Infinity) {
	if (lines.length === 0) {
		return null;
	}
	const line = lineAt(lines, y);
	const letter = closest(line.letters, ({ left, right }) => gap(x, left, right));
	if (gap(y, line.top, line.bottom) > reach || gap(x, letter.left, letter.right) > reach) {
		return null;
	}
	return { line, index: letter.index };
}

/** x에서 가까운 글자 사이의 자리. 글자의 가운데보다 왼쪽이면 그 글자 앞이다. */
export function boundaryAt(line, x) {
	const next = line.letters.find(({ left, right }) => x < (left + right) / 2);
	return next ? next.index : line.letters.at(-1).index + 1;
}

/** 손잡이가 있을 줄. 지금 줄에서 넉넉히 벗어났을 때만 다른 줄이다. */
export function keepLine(lines, line, y) {
	return gap(y, line.top, line.bottom) > (line.bottom - line.top) * LINE_SLACK ? lineAt(lines, y) : line;
}

// ── 손잡이 ──
// 넓힐 때는 단어씩, 줄일 때는 한 글자씩이다. 끝 손잡이를 기준으로만 적고, 시작 손잡이는 글자를 뒤집어 같은 계산을 쓴다.

function facing(letters, side, { start, end }) {
	return side === 'end'
		? { letters, edge: end, min: start + 1 }
		: { letters: [...letters].reverse(), edge: letters.length - start, min: letters.length - end + 1 };
}

function rangeAt(length, side, { start, end }, edge) {
	return side === 'end' ? { start, end: edge } : { start: length - edge, end };
}

/** 손잡이를 잡은 순간의 끌기 상태. range가 지금 범위다. */
export function startDrag(letters, side, range) {
	const faced = facing(letters, side, range);
	return { ...faced, side, range, raw: faced.edge, byLetter: false, delta: 0, limit: 0 };
}

/**
 * 손가락이 가리키는 글자 사이의 자리(boundary)로 손잡이를 옮긴 새 상태.
 * - 밖으로 가면 지나온 단어를 모두 담고, 지금 단어는 두 글자를 지났을 때 끝까지 담는다
 * - 안으로 돌아서면 그때 손잡이와 손가락의 차이(delta)를 기억해, 손가락이 한 글자 움직이면 한 글자만 준다.
 *   그 뒤로 단어의 끝(limit)까지는 다시 밖으로 가도 한 글자씩이다
 */
export function follow(drag, boundary) {
	const { letters, side } = drag;
	const raw = side === 'end' ? boundary : letters.length - boundary;
	let { edge, byLetter, delta, limit } = drag;

	if (!byLetter && raw < drag.raw) {
		byLetter = true;
		delta = edge - drag.raw;
		limit = wordEnd(letters, edge);
	}
	if (byLetter) {
		// 반대쪽 손잡이를 지나친 손가락도 남은 한 글자에 있는 것으로 본다. 그래야 돌아올 때도 그 단어 안에서 한 글자씩이다.
		const next = Math.max(raw + delta, drag.min);
		if (next <= limit) {
			edge = next;
			limit = wordEnd(letters, next);
		}
		else {
			byLetter = false;
		}
	}
	if (!byLetter && raw > edge) {
		const start = wordStart(letters, raw);
		const end = wordEnd(letters, raw);
		const passed = raw > start && raw - start >= Math.min(WORD_ENTRY, end - start);
		edge = Math.max(edge, passed ? end : backOverSpaces(letters, start));
	}
	edge = Math.max(edge, drag.min);
	return { ...drag, raw, edge, byLetter, delta, limit, range: rangeAt(letters.length, side, drag.range, edge) };
}

/**
 * 키보드로 손잡이를 한 번 옮긴 범위. 띄어쓰기에서는 멈추지 않고, 글의 끝이나 반대쪽 손잡이에서 멈춘다.
 *
 * @param direction 1(오른쪽) | -1(왼쪽)
 * @param byWord true면 단어씩, 아니면 한 글자씩
 */
export function stepEdge(letters, side, range, direction, byWord) {
	const faced = facing(letters, side, range);
	const outward = direction === (side === 'end' ? 1 : -1);
	const edge = outward ? stepOut(faced, byWord) : stepIn(faced, byWord);
	return rangeAt(letters.length, side, range, edge);
}

function stepOut({ letters, edge }, byWord) {
	let next = edge;
	while (next < letters.length && isSpace(letters[next])) {
		next += 1;
	}
	if (next === letters.length) {
		return edge;
	}
	return byWord ? wordEnd(letters, next) : next + 1;
}

function stepIn({ letters, edge, min }, byWord) {
	const inside = byWord ? wordStart(letters, edge) : edge - 1;
	return Math.max(min, backOverSpaces(letters, inside));
}
