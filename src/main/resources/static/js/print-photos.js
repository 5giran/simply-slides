// PDF 인쇄 화면이 사진을 넣는 방법 (docs/decisions/pdf.md "PDF의 사진").
//
// PDF를 만드는 크롬은 JPEG만 받은 그대로 PDF에 넣는다. 다른 형식(WebP, PNG)은 픽셀을 풀어 무손실로 다시 압축해서 넣는다.
// 우리 사진은 WebP라서, 그대로 두면 사진 300장 덱의 PDF가 286MB가 되고 크롬이 메모리 1GB를 넘긴다(docs/performance.md).
// 그래서 인쇄 화면이 사진을 한 장씩 받아 JPEG으로 바꾼 뒤 <img>에 넣는다. 이 일은 세 단계다.
//   1. holdPhotos: 그리기 모듈이 만든 <img>에서 주소를 떼어 둔다. 화면에 붙는 순간 브라우저가 WebP를 받아 풀어 두는 것을 막는다
//   2. 사진마다 크기를 고른다: 가로 1920 화면에 PDF를 띄웠을 때 그 사진이 차지하는 폭 이상에서 가장 작은 것
//   3. 한 장씩 차례로 받아 JPEG으로 바꿔 넣는다. 풀어 놓은 픽셀은 한 번에 한 장만 메모리에 있다

import { h, toDom } from './dom.js';

/** PDF를 띄울 화면의 가로 픽셀 수. 사진 크기를 고르는 기준이다. 서버가 주는 사진의 상한(app.pdf.image-width)과 같은 값이다. */
export const SCREEN_WIDTH = 1920;

/** JPEG 품질(0~1). 사진이 WebP(품질 80)에서 한 번 더 손실 압축되므로 낮게 잡지 않는다. */
export const JPEG_QUALITY = 0.85;

/**
 * 투명한 곳이 있어서 JPEG으로 바꾸지 못하는 사진의 가로 상한. 고치기 전에 PDF에 넣던 크기다.
 * 이런 사진은 크롬이 무손실로 다시 압축하므로(1920 한 장이 3MB쯤) 크게 넣으면 PDF와 메모리가 사진 수만큼 커진다.
 */
export const LOSSLESS_WIDTH = 1080;

/**
 * 트리의 사진 <img>에서 주소(src, srcset, sizes)를 떼어 data-photo에 옮긴 새 트리. 나머지는 그대로다.
 * data-photo는 srcset과 같은 모양이다("주소 480w, 주소 1920w").
 */
export function holdPhotos(node) {
	if (typeof node === 'string') {
		return node;
	}
	if (node.tag === 'img' && typeof node.attrs.srcset === 'string') {
		const { src, srcset, sizes, ...attrs } = node.attrs;
		return { ...node, attrs: { ...attrs, 'data-photo': srcset } };
	}
	return { ...node, children: node.children.map(holdPhotos) };
}

/** data-photo("주소 480w, 주소 1920w") → [{ url, width }], 작은 것부터. 주소에는 공백과 쉼표가 없다(image-fit.js safeImageUrl). */
export function photoCandidates(photo) {
	return photo.split(', ')
		.map((candidate) => candidate.split(' '))
		.map(([url, width]) => ({ url, width: Number.parseInt(width, 10) }))
		.sort((a, b) => a.width - b.width);
}

/** 필요한 폭 이상에서 가장 작은 것. 그런 크기가 없으면(원본이 작다) 가장 큰 것. candidates는 작은 것부터다. */
export function pickPhoto(candidates, neededWidth) {
	return candidates.find((candidate) => candidate.width >= neededWidth) ?? candidates.at(-1);
}

/** JPEG으로 바꾸지 못하는 사진에 쓸 크기: 필요한 폭과 LOSSLESS_WIDTH 가운데 작은 쪽으로 고른다. */
export function pickLosslessPhoto(candidates, neededWidth) {
	return pickPhoto(candidates, Math.min(neededWidth, LOSSLESS_WIDTH));
}

/**
 * 화면에 붙은 사진 <img>(holdPhotos가 주소를 떼어 둔 것)에 사진을 넣는다. 모두 들어가면 끝난다. 하나라도 못 넣으면 거절된다.
 *
 * @param root 인쇄 화면이 붙은 요소
 * @param pageWidth 한 쪽의 CSS 폭(px). 사진이 그려진 폭을 SCREEN_WIDTH 화면에서의 폭으로 바꾸는 데 쓴다
 */
export async function embedPhotos(root, pageWidth) {
	const images = [...root.querySelectorAll('img[data-photo]')];
	// 사진마다 필요한 폭. 재는 것은 칸이 아니라 사진 상자다(채우기에서는 사진이 칸보다 크게 그려지고 넘친 곳이 잘린다).
	// 같은 사진을 여러 칸이 쓰면 가장 크게 그리는 칸에 맞춰 한 번만 바꾼다.
	const neededWidths = new Map();
	for (const image of images) {
		const width = Math.round(image.getBoundingClientRect().width * SCREEN_WIDTH / pageWidth);
		neededWidths.set(image.dataset.photo, Math.max(neededWidths.get(image.dataset.photo) ?? 0, width));
	}
	// 한 장씩 차례로 바꾼다. 한꺼번에 하면 풀어 놓은 픽셀(1920x1080 한 장에 8MB)이 사진 수만큼 쌓인다.
	const canvas = toDom(h('canvas'));
	const sources = new Map();
	for (const [photo, neededWidth] of neededWidths) {
		sources.set(photo, await photoSource(photoCandidates(photo), neededWidth, canvas));
	}
	canvas.width = 0;
	canvas.height = 0;
	await Promise.all(images.map((image) => new Promise((resolve, reject) => {
		image.addEventListener('load', resolve, { once: true });
		image.addEventListener('error', () => reject(new Error('사진을 넣지 못했습니다.')), { once: true });
		image.src = sources.get(image.dataset.photo);
	})));
}

// <img>에 넣을 주소. 필요한 폭에 맞는 크기를 받아 JPEG으로 바꾼 것(blob:)이다.
// 투명한 곳이 있는 사진은 바꾸지 않는다(JPEG에는 투명이 없다). 대신 LOSSLESS_WIDTH 이하 크기의 주소를 그대로 돌려준다.
// <img>로 받지 않고 fetch로 받는다. <img>가 푼 픽셀은 브라우저가 쥐고 있어서 언제 놓을지 정할 수 없다(100장에서 400MB 차이).
// 여기서는 bitmap.close()로 바로 놓는다.
async function photoSource(candidates, neededWidth, canvas) {
	const { url } = pickPhoto(candidates, neededWidth);
	const response = await fetch(url);
	if (!response.ok) {
		throw new Error(`사진을 받지 못했습니다(${response.status}).`);
	}
	const bitmap = await createImageBitmap(await response.blob());
	canvas.width = bitmap.width;
	canvas.height = bitmap.height;
	const context = canvas.getContext('2d', { willReadFrequently: true });
	context.drawImage(bitmap, 0, 0);
	bitmap.close();
	if (hasTransparency(context.getImageData(0, 0, canvas.width, canvas.height).data)) {
		return pickLosslessPhoto(candidates, neededWidth).url;
	}
	const jpeg = await new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', JPEG_QUALITY));
	if (jpeg === null) {
		throw new Error('사진을 JPEG으로 바꾸지 못했습니다.');
	}
	return URL.createObjectURL(jpeg);
}

/** 픽셀 데이터(RGBA가 4바이트씩 이어진 배열)에 불투명하지 않은 픽셀이 하나라도 있는가. */
export function hasTransparency(rgba) {
	for (let alpha = 3; alpha < rgba.length; alpha += 4) {
		if (rgba[alpha] !== 255) {
			return true;
		}
	}
	return false;
}
