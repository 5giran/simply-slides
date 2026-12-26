// 사진의 보일 위치를 손으로 정한다: 이미지 패널의 미리보기에서 끌어 옮기고, 두 손가락으로 벌려 확대한다(docs/spec.md "이미지 칸").
// 저장하는 값은 기준점 버튼이 저장하던 것과 같은 "보일 영역"이다(원본에 대한 0~1 비율 네 개, 소수 여섯 자리). API는 그대로다.
// 위쪽은 순수 함수(좌표 계산)이고, 맨 아래 onPhotoMove만 화면의 이벤트를 듣는다.

import { setCssVariables } from './dom.js';
import { coverCrop, imageBox, round } from './image-fit.js';

/**
 * 확대 상한: 칸을 꽉 채운 크기의 몇 배까지 키우나.
 * 우리가 만드는 가장 큰 사진이 가로 1920px이라, 슬라이드를 덮는 칸에서 3배면 가로 640px만큼이 칸 전체에 그려진다.
 * 더 키우면 발표 화면과 PDF에서 흐린 것이 눈에 띈다.
 */
export const MAX_ZOOM = 3;

/** 방향키 한 번에 옮기는 거리(칸의 폭·높이에 대한 비율). */
export const KEY_MOVE = 0.05;
/** +, - 한 번의 확대 배수. */
export const KEY_ZOOM = 1.1;

// 두 손가락이 이보다 가까우면 확대로 보지 않는다. 거리가 조금만 달라져도 배수가 크게 뛴다.
const MIN_SPREAD_PX = 10;

// 끌 수 있는 미리보기와 그 안에서 지금 고르는 칸. image-panel.js가 붙인다.
const SURFACE = '[data-crop-surface]';
const TARGET = '[data-crop-target]';

// 키 → 조정. 방향키는 사진을 그 방향으로 옮긴다(끄는 것과 같은 방향). =는 Shift 없이 누른 +다.
const KEYS = {
	ArrowLeft: { dx: -KEY_MOVE },
	ArrowRight: { dx: KEY_MOVE },
	ArrowUp: { dy: -KEY_MOVE },
	ArrowDown: { dy: KEY_MOVE },
	'+': { factor: KEY_ZOOM },
	'=': { factor: KEY_ZOOM },
	'-': { factor: 1 / KEY_ZOOM },
};

/**
 * 보일 영역을 옮기고 키운 새 영역(줄이지 않은 값. 저장할 때는 storedCrop을 거친다).
 * 사진은 손가락을 따라가므로 보일 영역은 반대로 움직인다.
 * - 칸보다 작게 축소되지 않는다: 영역은 칸을 꽉 채우는 크기(coverCrop)보다 커지지 않는다
 * - 확대는 그 크기의 MAX_ZOOM배까지다. 이미 더 확대된 영역(다른 모양의 칸에서 만든 것)은 그대로 두고 더 확대만 막는다
 * - 사진의 끝을 넘지 않는다: 영역은 항상 원본 안에 있다
 *
 * @param crop 지금 보이는 영역. 칸과 같은 비율이어야 한다(image-fit.js shownCrop)
 * @param change.dx, change.dy 사진을 옮길 거리. 칸의 폭·높이에 대한 비율(오른쪽·아래가 +)
 * @param change.factor 확대 배수(1보다 크면 확대)
 * @param change.fx, change.fy 확대의 중심. 칸 안의 자리(0~1). 이 자리에 있던 곳이 확대한 뒤에도 그 자리에 남는다
 * @param ratio 이미지의 가로세로 비율
 * @param slotRatio 칸의 가로세로 비율
 */
export function adjustCrop(crop, { dx = 0, dy = 0, factor = 1, fx = 0.5, fy = 0.5 }, ratio, slotRatio) {
	const cover = coverCrop(ratio, slotRatio);
	const zoom = Number.isFinite(factor) && factor > 0 ? factor : 1;
	// 영역이 작을수록 크게 보인다.
	const smallest = Math.min(crop.width, cover.width / MAX_ZOOM);
	const width = clamp(crop.width / zoom, smallest, cover.width);
	const height = cover.height * (width / cover.width);
	// 중심(fx, fy)에 보이던 원본의 점이, 옮긴 뒤에는 (fx + dx, fy + dy)에 보이게 한다.
	const x = crop.x + fx * crop.width - (fx + dx) * width;
	const y = crop.y + fy * crop.height - (fy + dy) * height;
	return { x: clamp(x, 0, 1 - width), y: clamp(y, 0, 1 - height), width, height };
}

/**
 * 저장하는 모양으로 줄인다: 소수 여섯 자리. 줄인 뒤에도 원본 밖으로 나가지 않게 x, y는 줄인 폭·높이에서 다시 본다.
 * 서버는 x + width, y + height가 1을 넘으면 400(INVALID_CROP)으로 거부한다.
 */
export function storedCrop(crop) {
	const width = round(crop.width, 6);
	const height = round(crop.height, 6);
	return {
		x: Math.min(round(crop.x, 6), round(1 - width, 6)),
		y: Math.min(round(crop.y, 6), round(1 - height, 6)),
		width,
		height,
	};
}

/**
 * 손가락들이 움직이기 전과 뒤의 자리 → adjustCrop에 넘길 조정.
 * - 옮김: 손가락들의 가운데가 움직인 거리
 * - 확대: 두 손가락 사이가 벌어진 배수(한 손가락이면 1)
 * - 중심: 움직이기 전 손가락들의 가운데. 칸 밖이면 칸의 가운데로 한다
 *   (미리보기의 어디를 끌어도 지금 칸의 사진이 움직인다. 구성원 사진은 작아서 그 위에 두 손가락을 올릴 수 없다)
 *
 * @param before, after 손가락들의 자리 [{ x, y }]. 화면 px이고 순서가 같다. 둘까지만 본다
 * @param rect 칸이 화면에서 차지하는 사각형({ left, top, width, height })
 */
export function gestureOf(before, after, rect) {
	const from = middle(before);
	const to = middle(after);
	const spread = before.length > 1 ? distance(before[0], before[1]) : 0;
	const fx = (from.x - rect.left) / rect.width;
	const fy = (from.y - rect.top) / rect.height;
	const inside = fx >= 0 && fx <= 1 && fy >= 0 && fy <= 1;
	return {
		dx: (to.x - from.x) / rect.width,
		dy: (to.y - from.y) / rect.height,
		factor: spread >= MIN_SPREAD_PX && after.length > 1 ? distance(after[0], after[1]) / spread : 1,
		fx: inside ? fx : 0.5,
		fy: inside ? fy : 0.5,
	};
}

function middle(points) {
	const [a, b = a] = points;
	return { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
}

function distance(a, b) {
	return Math.hypot(a.x - b.x, a.y - b.y);
}

function clamp(value, min, max) {
	return Math.min(Math.max(value, min), max);
}

function sameCrop(a, b) {
	return ['x', 'y', 'width', 'height'].every((name) => Math.abs(a[name] - b[name]) < 1e-6);
}

/**
 * 미리보기에서 사진을 끌고 벌리는 것을 듣는다. 키보드로는 미리보기에 포커스를 두고 방향키와 +, -를 쓴다.
 * - 움직이는 동안에는 미리보기의 <img>만 옮긴다(상태도 서버도 건드리지 않는다)
 * - 손가락을 모두 뗐을 때(키보드는 키에서 손을 뗄 때) 한 번 save를 부른다. 달라진 것이 없으면 부르지 않는다
 * - 브라우저가 동작을 가져가면(pointercancel) 저장하지 않고 미리보기를 되돌린다
 *
 * 미리보기에는 CSS로 touch-action: none을 준다(app.css). 없으면 브라우저가 판을 스크롤하거나 화면을 확대하면서 동작을 가져간다.
 *
 * @param container 패널을 다시 그려도 남아 있는 바깥 요소. 끄는 사이에 패널이 다시 그려질 수 있어서(올리기, 처리 결과) 여기서 듣는다
 * @param current () => 지금 칸을 옮길 수 있으면 { crop, ratio, slotRatio }, 아니면 null (image-panel.js cropTarget)
 * @param save (crop) => 저장할 영역을 받는다
 */
export function onPhotoMove(container, { current, save }) {
	const fingers = new Map(); // pointerId → { x, y }. 둘까지만 센다
	let move = null; // 하고 있는 조정: { ratio, slotRatio, from: 시작할 때의 영역, crop: 지금 영역, rect: 칸의 사각형 }

	function begin() {
		const target = current();
		const slot = container.querySelector(TARGET);
		if (!target || !slot) {
			return false;
		}
		move = { ...target, from: target.crop, rect: slot.getBoundingClientRect() };
		return true;
	}

	// 패널이 다시 그려졌을 수 있으므로 <img>는 그릴 때마다 찾는다.
	function paint() {
		const img = container.querySelector(TARGET)?.querySelector('img');
		if (img) {
			const box = imageBox({ crop: move.crop }, move.ratio, move.slotRatio);
			setCssVariables(img, { '--image-x': box.x, '--image-y': box.y, '--image-width': box.width, '--image-height': box.height });
		}
	}

	function apply(change) {
		move.crop = adjustCrop(move.crop, change, move.ratio, move.slotRatio);
		paint();
	}

	function finish() {
		const done = move;
		move = null;
		if (done !== null) {
			const crop = storedCrop(done.crop);
			if (!sameCrop(crop, storedCrop(done.from))) {
				save(crop);
			}
		}
	}

	const point = (event) => ({ x: event.clientX, y: event.clientY });

	container.addEventListener('pointerdown', (event) => {
		const surface = event.target.closest(SURFACE);
		if (surface === null || (event.pointerType === 'mouse' && event.button !== 0)) {
			return;
		}
		// 떼는 신호를 놓친 손가락이 남아 있으면(끄는 사이에 다시 그려짐) 버리고 처음부터 센다.
		if (event.isPrimary && fingers.size > 0) {
			fingers.clear();
			move = null;
		}
		if (fingers.size >= 2 || (move === null && !begin())) {
			return;
		}
		fingers.set(event.pointerId, point(event));
		// 마우스는 미리보기 밖으로 나가면 신호가 끊긴다. 붙잡아 두면 밖에서 떼어도 pointerup이 여기로 온다.
		surface.setPointerCapture(event.pointerId);
	});

	container.addEventListener('pointermove', (event) => {
		if (move === null || !fingers.has(event.pointerId)) {
			return;
		}
		const before = [...fingers.values()];
		fingers.set(event.pointerId, point(event));
		apply(gestureOf(before, [...fingers.values()], move.rect));
	});

	container.addEventListener('pointerup', (event) => {
		if (fingers.delete(event.pointerId) && fingers.size === 0) {
			finish();
		}
	});

	container.addEventListener('pointercancel', (event) => {
		if (!fingers.has(event.pointerId)) {
			return;
		}
		fingers.clear();
		if (move !== null) {
			move.crop = move.from;
			paint();
			move = null;
		}
	});

	container.addEventListener('keydown', (event) => {
		const usable = Object.hasOwn(KEYS, event.key) && !event.ctrlKey && !event.metaKey && !event.altKey && event.target.closest(SURFACE) !== null;
		if (!usable || (move === null && !begin())) {
			return;
		}
		event.preventDefault(); // 방향키가 판을 스크롤하지 않게 한다
		apply(KEYS[event.key]);
	});

	// 손가락으로 끄는 중이면 손가락을 뗄 때 저장한다.
	const release = () => {
		if (fingers.size === 0) {
			finish();
		}
	};
	container.addEventListener('keyup', release);
	container.addEventListener('focusout', release);
}
