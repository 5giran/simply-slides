// 장을 넘기는 순간. 편집 화면(stage.js)과 재생 화면(player.js)이 같은 방법으로 바꾼다.
// 넘길 때 화면 전체를 다시 그리지 않는다. 버튼을 새로 만들면 아이콘(<use>)이, 사진을 새로 만들면 사진이 한순간 비어 깜빡인다.
// 그래서 새 장만 만들어 사진을 준비시킨 뒤, 앞 장 위로 덮는다. 나머지 요소는 그대로 둔다.

// 새 장의 사진을 기다리는 상한. 넘으면 그냥 바꾼다(사진 자리에는 대표 색이 먼저 보인다).
export const SLIDE_WAIT_MS = 150;

/** 요소 안의 사진이 모두 그릴 준비가 될 때까지 기다린다. 받지 못한 사진이 있거나 limit(ms)이 지나면 더 기다리지 않는다. */
export async function imagesReady(element, limit = SLIDE_WAIT_MS) {
	const images = [...element.querySelectorAll('img')];
	if (images.length === 0) {
		return;
	}
	let timer;
	const timeout = new Promise((resolve) => {
		timer = setTimeout(resolve, limit);
	});
	await Promise.race([Promise.allSettled(images.map((image) => image.decode())), timeout]);
	clearTimeout(timer);
}

/**
 * 넘기기를 맡는다. 준비하는 사이에 또 넘기면 앞의 것은 버리고 마지막 장만 보여 준다.
 *
 * @param draw (순서) => 그 장의 새 요소
 * @param show (순서, 요소, 방향) => 준비가 끝났을 때. 여기서 화면의 상태를 바꾸고 요소를 넣는다
 * @returns
 *   - turn(순서, 방향): 넘기기 시작
 *   - target(지금 순서): 준비하고 있는 장. 없으면 지금 순서. 빠르게 두 번 넘기면 두 장을 가게 한다
 *   - cancel(): 준비하던 것을 버린다. 화면 전체를 다시 그리기 전에 부른다
 */
export function slideTurner({ draw, show, ready = imagesReady }) {
	let pending = null; // 준비하고 있는 장: { index }
	return {
		async turn(index, direction) {
			const turning = { index };
			pending = turning;
			const slide = draw(index);
			await ready(slide);
			if (pending !== turning) {
				return;
			}
			pending = null;
			show(index, slide, direction);
		},
		target: (current) => pending?.index ?? current,
		cancel() {
			pending = null;
		},
	};
}

/**
 * host 안의 장을 새 장으로 바꾼다. 새 장은 넘긴 방향에서 들어와 앞 장을 덮고, 다 덮으면 앞 장을 치운다.
 * 움직임은 app.css에 있다. "동작 줄이기"를 켠 기기에는 움직임이 없어서 바로 치운다.
 *
 * @param direction 1(다음 장: 오른쪽에서) | -1(이전 장: 왼쪽에서)
 */
export function replaceSlide(host, slide, direction) {
	const covered = [...host.children];
	for (const old of covered) {
		old.inert = true; // 덮이는 동안 눌리거나 읽히지 않게
	}
	slide.classList.add(direction > 0 ? 'slide--from-right' : 'slide--from-left');
	host.append(slide);
	// 다 들어오기 전에 또 넘기면 이 장도 치워지고 움직임이 취소된다(finished가 거절된다). 그때도 앞 장은 치운다.
	Promise.allSettled(slide.getAnimations().map((animation) => animation.finished)).then(() => {
		covered.forEach((old) => old.remove());
		slide.classList.remove('slide--from-right', 'slide--from-left');
	});
}
