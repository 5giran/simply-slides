// 강조할 글자 범위(content.emphasis)의 규칙. 한 장에 하나이고, 없으면 첫 글 칸 전체다(docs/spec.md "강조 고르기").
// 순수 함수다. 범위는 모두 { start, end }이고 단위는 UTF-16이며 end는 포함하지 않는다(서버의 LayoutRules와 같다).
// 값이 맞는지의 최종 판단은 서버가 한다.

// 강조를 고를 수 있는 레이아웃의 글 칸. 첫 칸이 고르기 전의 강조다. 레이아웃이 늘면 여기에 한 줄을 더한다.
const EMPHASIS_FIELDS = {
	STATEMENT: ['text'],
	PHOTO_TEXT: ['text'],
};

/** 강조를 고를 수 있는 글 칸의 이름들. 고를 수 없는 레이아웃이면 빈 배열. */
export function emphasisFields(layout) {
	return EMPHASIS_FIELDS[layout] ?? [];
}

/**
 * 이 장의 강조. 값이 없거나 글을 벗어나면 첫 글 칸 전체다. 고를 수 없는 레이아웃이면 null.
 * 양 끝의 빈칸은 뗀 범위다.
 *
 * @returns { field, start, end, whole } whole은 앞뒤 빈칸을 뺀 글 전체를 덮는가
 */
export function emphasisOf(layout, content) {
	const fields = emphasisFields(layout);
	if (fields.length === 0) {
		return null;
	}
	const { field, start, end } = content.emphasis ?? {};
	if (fields.includes(field) && isInside(textOf(content, field), start, end)) {
		return { field, ...trimmed(textOf(content, field), { start, end }), whole: coversAll(textOf(content, field), { start, end }) };
	}
	const text = textOf(content, fields[0]);
	return { field: fields[0], ...(trimmed(text, { start: 0, end: text.length }) ?? { start: 0, end: 0 }), whole: true };
}

/**
 * 강조를 옮긴 새 내용. 양 끝의 빈칸은 뗀다.
 * 첫 글 칸 전체면 값을 지운다(글을 더 써도 전체가 칠해진 채로 남는다). 빈칸뿐이면 받은 내용 그대로다.
 */
export function withEmphasis(layout, content, { field, start, end }) {
	const range = trimmed(textOf(content, field), { start, end });
	if (range === null) {
		return content;
	}
	if (field === emphasisFields(layout)[0] && coversAll(textOf(content, field), range)) {
		const { emphasis: removed, ...rest } = content;
		return rest;
	}
	return { ...content, emphasis: { field, ...range } };
}

/**
 * 글을 before에서 after로 고쳤을 때 강조가 옮겨 갈 범위. 강조한 글자가 모두 사라졌으면 null.
 * 같은 앞부분과 같은 뒷부분을 빼면 바뀐 구간이 나온다: 전 [same, oldEnd), 후 [same, newEnd).
 */
export function movedRange(before, after, { start, end }) {
	const [same, sameTail] = commonEnds(before, after);
	const oldEnd = before.length - sameTail;
	const newEnd = after.length - sameTail;
	const grown = newEnd - oldEnd;

	const moved = () => {
		if (oldEnd <= start) { // 강조보다 앞
			return { start: start + grown, end: end + grown };
		}
		if (same >= end) { // 강조보다 뒤
			return { start, end };
		}
		if (same <= start && oldEnd >= end) { // 강조한 글자가 모두 바뀜
			return null;
		}
		if (same >= start && oldEnd <= end) { // 강조의 안쪽
			return { start, end: end + grown };
		}
		if (same < start) { // 강조의 앞쪽 끝에 걸침
			return { start: newEnd, end: end + grown };
		}
		return { start, end: same }; // 강조의 뒤쪽 끝에 걸침
	};
	const range = moved();
	return range && trimmed(after, range);
}

/** 강조 버튼에 보일 글: 지금 강조한 글자. 줄바꿈과 이어진 빈칸은 빈칸 하나로 보인다. */
export function emphasizedText(layout, content) {
	const range = emphasisOf(layout, content);
	return range === null ? '' : textOf(content, range.field).slice(range.start, range.end).replace(/\s+/g, ' ').trim();
}

// ── 고르는 중 ── picking = { slideId, layout, content }. content는 [완료]를 누르기 전까지 화면에만 있는 내용이다.

/** 덱을 다시 읽은 뒤에도 이어서 고를 수 있으면 picking 그대로, 장이 없거나 레이아웃이나 글이 달라졌으면 null. */
export function resumePicking(picking, slides) {
	const slide = picking && slides.find((candidate) => candidate.id === picking.slideId);
	const same = slide && slide.layout === picking.layout
		&& emphasisFields(slide.layout).every((field) => textOf(slide.content, field) === textOf(picking.content, field));
	return same ? picking : null;
}

/** 저장할 내용: 지금 장의 내용에 고른 범위만 넣은 것. 바뀐 것이 없으면 null. */
export function pickedContent(slide, picking) {
	const before = emphasisOf(slide.layout, slide.content);
	const after = emphasisOf(slide.layout, picking.content);
	if (before.field === after.field && before.start === after.start && before.end === after.end) {
		return null;
	}
	return withEmphasis(slide.layout, slide.content, after);
}

// ── 글자 다루기 ──

function textOf(content, field) {
	return typeof content[field] === 'string' ? content[field] : '';
}

function isInside(text, start, end) {
	return Number.isInteger(start) && Number.isInteger(end) && start >= 0 && start < end && end <= text.length
		&& !splitsLetter(text, start) && !splitsLetter(text, end) && text.slice(start, end).trim() !== '';
}

/** 이 자리가 UTF-16 두 칸을 쓰는 글자(그림 글자 등)의 가운데인가. */
function splitsLetter(text, index) {
	return /^[\uD800-\uDBFF][\uDC00-\uDFFF]$/.test(text.slice(Math.max(0, index - 1), index + 1));
}

/** 양 끝의 빈칸을 뗀 범위. 빈칸뿐이면 null. */
function trimmed(text, { start, end }) {
	const part = text.slice(start, end);
	if (part.trim() === '') {
		return null;
	}
	return { start: start + part.length - part.trimStart().length, end: end - (part.length - part.trimEnd().length) };
}

function coversAll(text, { start, end }) {
	const all = trimmed(text, { start: 0, end: text.length });
	return all !== null && start <= all.start && end >= all.end;
}

/** 두 글의 같은 앞부분과 같은 뒷부분의 길이. 서로 겹치지 않고, 글자의 가운데에서 끝나지 않는다. */
function commonEnds(before, after) {
	const shorter = Math.min(before.length, after.length);
	let head = 0;
	while (head < shorter && before[head] === after[head]) {
		head += 1;
	}
	if (splitsLetter(before, head) || splitsLetter(after, head)) {
		head -= 1;
	}
	let tail = 0;
	while (tail < shorter - head && before[before.length - 1 - tail] === after[after.length - 1 - tail]) {
		tail += 1;
	}
	if (splitsLetter(before, before.length - tail) || splitsLetter(after, after.length - tail)) {
		tail -= 1;
	}
	return [head, tail];
}
