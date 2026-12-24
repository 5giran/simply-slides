// 가로로 미는 동작(스와이프)으로 장 넘기기. 재생 화면(player.js)과 편집 화면(edit.js)이 같은 기준으로 판별한다.
// 판별은 순수 함수다(움직인 거리 → 방향). 듣는 일(onSwipe)만 DOM 이벤트를 쓴다.

// 손가락이 가로로 이만큼 넘게 움직이면 탭이 아니라 넘기기(스와이프)로 본다.
export const SWIPE_PX = 40;

/**
 * 누른 자리에서 뗀 자리까지 움직인 거리 → 넘길 방향.
 * 가로로 SWIPE_PX 넘게, 그리고 세로보다 가로로 더 많이 움직였을 때만 넘기기다.
 *
 * @param dx 가로로 움직인 거리(px, 오른쪽이 양수)
 * @param dy 세로로 움직인 거리(px, 아래가 양수)
 * @returns 1(왼쪽으로 밀었다: 다음 장) | -1(오른쪽으로 밀었다: 이전 장) | 0(넘기기가 아니다)
 */
export function swipeDirection(dx, dy) {
	if (Math.abs(dx) <= SWIPE_PX || Math.abs(dx) <= Math.abs(dy)) {
		return 0;
	}
	return dx < 0 ? 1 : -1;
}

// 화면 배율이 이보다 크면 확대해 보는 중이다. 벌렸다 오므린 뒤 배율이 정확히 1로 돌아오지 않는 것은 봐준다.
const ZOOMED_SCALE = 1.01;

/**
 * 화면을 확대해 보는 중인가(두 손가락으로 벌린 뒤). 그동안 한 손가락은 확대한 화면을 옮기는 데 쓰이므로 넘기지 않는다.
 * 배율을 알려 주지 않는 브라우저에서는 확대하지 않은 것으로 본다.
 *
 * @param viewport 화면에 보이는 영역(window.visualViewport). 테스트에서는 가짜를 넣는다
 */
export function zoomedIn(viewport = globalThis.visualViewport) {
	return (viewport?.scale ?? 1) > ZOOMED_SCALE;
}

/**
 * container 안에서 selector에 맞는 곳을 손가락으로 밀었다 떼면 swipe(방향)을 부른다. 방향은 swipeDirection의 1 | -1이다.
 * - 손가락과 펜만 듣는다. 마우스로 끄는 것은 글자를 고르는 동작이라 넘기기로 보지 않는다.
 * - 손가락 하나로 한 동작만 본다. 두 번째 손가락이 닿으면(확대) 그 동작은 버린다.
 * - 브라우저가 동작을 가져가면(세로 스크롤, 화면 확대, 가장자리의 뒤로 가기) pointercancel이 오고, 그 동작도 버린다.
 *   가로로 미는 손가락이 여기까지 오려면 그 자리의 CSS가 touch-action으로 가로 움직임을 브라우저에 주지 않아야 한다(app.css .stage).
 * container는 화면을 다시 그려도 남아 있는 바깥 요소여야 한다(ui.js onLongPress와 같다).
 *
 * @param enabled () => 지금 넘겨도 되는가. 누르는 순간에 묻는다
 * @param swipe (방향) => 넘기기
 */
export function onSwipe(container, selector, { enabled, swipe }) {
	let press = null; // 누른 손가락: { pointerId, x, y }. 넘기기로 볼 동작이 아니면 null

	container.addEventListener('pointerdown', (event) => {
		const usable = event.isPrimary && event.pointerType !== 'mouse' && event.target.closest(selector) !== null && enabled();
		press = usable ? { pointerId: event.pointerId, x: event.clientX, y: event.clientY } : null;
	});
	container.addEventListener('pointerup', (event) => {
		if (press === null || event.pointerId !== press.pointerId) {
			return;
		}
		const direction = swipeDirection(event.clientX - press.x, event.clientY - press.y);
		press = null;
		if (direction !== 0) {
			swipe(direction);
		}
	});
	container.addEventListener('pointercancel', () => {
		press = null;
	});
}
