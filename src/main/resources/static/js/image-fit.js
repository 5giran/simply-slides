// 이미지 칸 계산: 어떤 주소를 쓸지(srcset·sizes), 칸 안 어디에 얼마나 크게 놓을지.
// 순수 함수만 있다. 서버 응답의 값을 검사해서, 검사를 통과한 값만 그리기 모듈로 넘긴다.

/**
 * 이미지 칸의 가로세로 비율(가로 / 세로). slide.css가 정한 칸의 모양과 같아야 한다.
 * - cover(표지 배경), full-photo(사진 꽉): 슬라이드 전체 = 16:9
 * - photo-text(사진+글): 슬라이드 왼쪽 절반 = 8:9
 * - member(구성원 사진): 정사각형
 */
export const SLOT_RATIOS = { cover: 16 / 9, 'full-photo': 16 / 9, 'photo-text': 8 / 9, member: 1 };

// 칸의 폭이 슬라이드 폭에서 차지하는 비율. sizes(브라우저가 받을 크기를 고르는 기준)를 만드는 데 쓴다.
// 구성원 사진은 사람 수에 따라 9~16%인데 큰 쪽으로 적는다(작게 적으면 흐린 사진을 받는다).
const SLOT_WIDTHS = { cover: 1, 'full-photo': 1, 'photo-text': 0.5, member: 0.16 };

/** 이미지 목록(API 응답의 images) → ID로 찾는 Map. 그리기 모듈이 이 모양으로 받는다. */
export function imageMap(images) {
	return new Map((images ?? []).map((image) => [image.id, image]));
}

/** 대표 색은 서버가 주는 #rrggbb만 쓴다. 다른 모양이면 null(색 없이 그린다). */
export function safeColor(value) {
	return typeof value === 'string' && /^#[0-9a-f]{6}$/i.test(value) ? value.toLowerCase() : null;
}

/**
 * 이미지 주소는 http(s)로 시작하는 절대 주소만 쓴다.
 * 공백과 쉼표가 든 주소도 버린다. srcset은 공백과 쉼표로 후보를 나누므로 주소 하나가 여러 후보로 읽힐 수 있다.
 */
export function safeImageUrl(value) {
	if (typeof value !== 'string' || /[\s,]/.test(value)) {
		return null;
	}
	try {
		const url = new URL(value);
		return url.protocol === 'https:' || url.protocol === 'http:' ? value : null;
	}
	catch {
		return null;
	}
}

/**
 * Pixabay가 준 링크(작가 페이지, 사진 페이지)는 `https://pixabay.com/`으로 시작할 때만 쓴다. 아니면 null이고, 화면은 링크 없이 글자만 보여 준다.
 * 서버도 같은 검사를 거쳐 저장하지만 href에 넣는 쪽에서 한 번 더 본다. 끝의 /까지 맞춰 보므로 `pixabay.com.evil.example`은 통과하지 못한다.
 */
export function pixabayLink(value) {
	return typeof value === 'string' && value.startsWith('https://pixabay.com/') ? value : null;
}

/** 이미지의 가로세로 비율. 서버가 준 가로세로가 양의 정수일 때만 믿는다. 없으면 null. */
export function imageRatio(image) {
	const { width, height } = image ?? {};
	return Number.isInteger(width) && Number.isInteger(height) && width > 0 && height > 0 ? width / height : null;
}

/**
 * <img>에 넣을 주소 묶음. 그릴 수 없는 이미지(처리 중, 실패, 쓸 수 있는 주소 없음)면 null.
 *
 * @param image API 응답의 이미지 하나({ status, width, height, variants: [{ width, url }] })
 * @param kind 칸의 종류(SLOT_RATIOS의 키)
 * @param slideVw 슬라이드가 화면 폭의 몇 %로 그려지는가(편집·재생 100, 2열 썸네일 50)
 * @returns { src, srcset, sizes, width?, height? }
 *   - srcset: "주소 480w, 주소 1080w, 주소 1920w". 브라우저가 sizes와 화면 배율을 곱해 필요한 크기 하나만 받는다
 *   - 원본이 작아 크기가 하나뿐이어도 같은 모양이다(후보가 하나인 srcset)
 */
export function imageSources(image, kind, slideVw = 100) {
	if (image?.status !== 'READY' || !Array.isArray(image.variants)) {
		return null;
	}
	const variants = image.variants
		.filter((variant) => Number.isInteger(variant?.width) && variant.width > 0 && safeImageUrl(variant.url) !== null)
		.sort((a, b) => a.width - b.width);
	if (variants.length === 0) {
		return null;
	}
	// srcset을 모르는 브라우저가 쓸 주소: 1080 이상에서 가장 작은 것, 없으면 가장 큰 것.
	const fallback = variants.find((variant) => variant.width >= 1080) ?? variants.at(-1);
	const sources = {
		src: fallback.url,
		srcset: variants.map((variant) => `${variant.url} ${variant.width}w`).join(', '),
		sizes: `${round(slideVw * SLOT_WIDTHS[kind], 2)}vw`,
	};
	if (imageRatio(image) !== null) {
		sources.width = image.width;
		sources.height = image.height;
	}
	return sources;
}

/**
 * 칸을 꽉 채우는 가장 큰 "보일 영역"(원본에 대한 0~1 비율, 왼쪽 위가 원점). 칸과 같은 비율이고 원본의 가운데에 있다.
 * 사진을 넣은 직후에 보이는 모습이고, 보일 위치를 끌어 정할 때는 이 크기가 가장 작게 보이는 한계다(js/image-move.js).
 *
 * @param ratio 이미지의 가로세로 비율
 * @param slotRatio 칸의 가로세로 비율
 */
export function coverCrop(ratio, slotRatio) {
	if (ratio > slotRatio) {
		// 이미지가 칸보다 옆으로 길다: 높이는 다 보이고 좌우가 잘린다.
		const width = slotRatio / ratio;
		return { x: (1 - width) / 2, y: 0, width, height: 1 };
	}
	const height = ratio / slotRatio;
	return { x: 0, y: (1 - height) / 2, width: 1, height };
}

/**
 * 채우기에서 지금 이 칸에 보이는 영역. 항상 칸과 같은 비율이다.
 * 저장된 영역이 없거나 쓸 수 없으면 가운데다. 다른 모양의 칸에서 만든 영역은 가운데를 지키면서 이 칸의 비율로 줄인다.
 *
 * @param crop 슬라이드 내용에 저장된 영역({ x, y, width, height }). 없으면 undefined
 */
export function shownCrop(crop, ratio, slotRatio) {
	return fitCrop(validCrop(crop) ? crop : coverCrop(ratio, slotRatio), ratio, slotRatio);
}

/**
 * 칸 안에서 이미지 상자가 놓일 자리. 네 값 모두 칸 크기에 대한 비율이다(칸의 왼쪽 위가 원점, 1 = 칸의 폭·높이).
 * slide.css가 이 네 값으로 <img>의 left·top·width·height를 정한다. 칸 밖으로 나간 부분은 칸이 잘라낸다.
 * 상자의 비율은 항상 이미지의 비율과 같다(찌그러지지 않는다).
 *
 * - 전체 보이기(CONTAIN): 이미지 전체가 칸 안에 들어가는 가장 큰 상자를 가운데에 둔다. 상자는 칸보다 작거나 같다
 * - 채우기(COVER): 보일 영역이 칸을 꽉 채우도록 상자를 키우고 민다. 상자는 칸보다 크거나 같다
 *
 * @param slot 슬라이드 내용의 이미지 칸({ fit?, crop? })
 * @param ratio 이미지의 가로세로 비율. 모르면(null) 칸에 꽉 찬 상자를 돌려준다
 * @param slotRatio 칸의 가로세로 비율
 */
export function imageBox(slot, ratio, slotRatio) {
	if (ratio === null) {
		return { x: 0, y: 0, width: 1, height: 1 };
	}
	if (slot?.fit === 'CONTAIN') {
		const width = Math.min(1, ratio / slotRatio);
		const height = Math.min(1, slotRatio / ratio);
		return { x: round((1 - width) / 2, 6), y: round((1 - height) / 2, 6), width: round(width, 6), height: round(height, 6) };
	}
	const crop = shownCrop(slot?.crop, ratio, slotRatio);
	return {
		x: round(-crop.x / crop.width, 6),
		y: round(-crop.y / crop.height, 6),
		width: round(1 / crop.width, 6),
		height: round(1 / crop.height, 6),
	};
}

// 영역의 비율이 칸과 다르면(다른 모양의 칸에서 만든 영역) 영역의 가운데를 지키면서 칸의 비율로 줄인다.
// 그대로 늘려 그리면 이미지가 찌그러진다.
function fitCrop(crop, ratio, slotRatio) {
	const cropRatio = (crop.width * ratio) / crop.height;
	if (cropRatio > slotRatio) {
		const width = (crop.height * slotRatio) / ratio;
		return { ...crop, x: crop.x + (crop.width - width) / 2, width };
	}
	const height = (crop.width * ratio) / slotRatio;
	return { ...crop, y: crop.y + (crop.height - height) / 2, height };
}

// 서버(LayoutRules)와 같은 조건: 네 값이 모두 있고, 넓이가 있고, 원본 밖으로 나가지 않는다.
function validCrop(crop) {
	if (crop === null || typeof crop !== 'object') {
		return false;
	}
	const { x, y, width, height } = crop;
	return [x, y, width, height].every(Number.isFinite)
		&& x >= 0 && y >= 0 && width > 0 && height > 0 && x + width <= 1 + 1e-9 && y + height <= 1 + 1e-9;
}

/** 소수 digits자리로 줄인다. 화면에 넣는 값과 저장하는 값(보일 영역은 여섯 자리)에 쓴다. */
export function round(value, digits) {
	const unit = 10 ** digits;
	return Math.round(value * unit) / unit + 0; // + 0: -0을 0으로
}
