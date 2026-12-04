// 덱의 슬라이드 목록을 다루는 순수 함수들. 서버 응답을 화면 상태에 반영할 때 쓴다.
// 원래 목록은 바꾸지 않고 새 목록을 돌려준다. 순서(position)는 항상 0부터 빈틈없이 이어진다.

/** 서버가 돌려준 새 슬라이드를 그 자리에 끼운다. */
export function insertSlide(slides, added) {
	return renumber([...slides.slice(0, added.position), added, ...slides.slice(added.position)]);
}

export function removeSlide(slides, slideId) {
	return renumber(slides.filter((slide) => slide.id !== slideId));
}

export function replaceSlide(slides, changed) {
	return slides.map((slide) => (slide.id === changed.id ? changed : slide));
}

/** 순서 변경 응답([{ id, position }])대로 다시 줄 세운다. */
export function applyOrder(slides, order) {
	const positionOf = new Map(order.map((entry) => [entry.id, entry.position]));
	return slides
		.map((slide) => ({ ...slide, position: positionOf.get(slide.id) ?? slide.position }))
		.sort((a, b) => a.position - b.position);
}

/**
 * 전체보기의 "옮기기"에서 보여 줄 칸들.
 * 옮길 슬라이드를 뺀 줄의 사이사이에 들어갈 자리(빈 칸)를 넣는다. 앞표지 앞과 뒷표지 뒤에는 자리가 없다.
 * 빈 칸의 position은 서버의 "이 슬라이드를 N번째 자리로"에 그대로 보내는 값이다.
 *
 * @returns [{ slide } | { slot: true, position, current }] (current: 지금 있는 자리)
 */
export function moveCells(slides, movingId) {
	const moving = slides.find((slide) => slide.id === movingId);
	const rest = slides.filter((slide) => slide.id !== movingId);
	const cells = [];
	rest.forEach((slide, index) => {
		if (index > 0) {
			cells.push({ slot: true, position: index, current: index === moving.position });
		}
		cells.push({ slide });
	});
	return cells;
}

function renumber(slides) {
	return slides.map((slide, position) => (slide.position === position ? slide : { ...slide, position }));
}
