// 사진 올리기: 고른 파일 → 줄이기 → 업로드 주소 발급 → 저장소로 PUT → 완료 알림 → 처리 결과 조회.
// 파일은 API 서버를 거치지 않고 저장소로 바로 간다. 서버에는 짧은 요청만 보낸다(docs/api.md "이미지").
// 상한과 기다리는 시간은 이 파일 위쪽의 상수 한 곳에 있다.

import { ApiError, putFile } from './api.js';
import { h, toDom } from './dom.js';

/** 고를 수 있는 형식. 서버(발급 단계의 415)와 같다. */
export const ACCEPTED_TYPES = ['image/jpeg', 'image/png', 'image/webp'];
// 올리기 전에 긴 변을 이 크기로 줄인다(docs/spec.md "업로드"). 가장 큰 결과물이 가로 1920이라 이보다 크게 보낼 이유가 없다.
const MAX_EDGE = 2048;
// 줄일 때의 JPEG·WebP 품질. 서버가 한 번 더 압축하므로 높게 잡아 손실이 두 번 쌓이지 않게 한다.
const QUALITY = 0.92;
// 서버의 파일 크기 상한(20MB)과 같다. 넘으면 주소를 요청하기 전에 알린다.
const MAX_FILE_BYTES = 20 * 1024 * 1024;

// 처리 결과 조회: 처음 10초는 1초마다(2048px 사진은 보통 1~2초에 끝난다), 그 뒤로는 3초마다.
const POLL_FAST_MS = 1000;
const POLL_FAST_UNTIL_MS = 10_000;
const POLL_SLOW_MS = 3000;
// 이만큼 기다려도 끝나지 않으면 조회를 멈춘다. 서버의 처리 상한이 한 장에 30초이고 동시에 2장이 돌므로,
// 앞에 6장이 모두 상한까지 걸려도(30초 x 3번) 내 차례가 끝나는 시간이다.
// 멈춰도 이미지는 서버에서 계속 처리된다. 화면은 목록을 다시 읽을 때 이어서 조회한다.
const POLL_GIVE_UP_MS = 120_000;

// 대기열이 찼을 때(503 QUEUE_FULL) 완료 알림을 다시 보내는 횟수. 파일은 이미 올라가 있어서 알림만 다시 보낸다.
// 서버가 Retry-After로 5초를 주므로 6번이면 30초, 처리 상한 한 번만큼 기다린다.
const COMPLETE_RETRIES = 6;
const RETRY_AFTER_DEFAULT_S = 5;
const RETRY_AFTER_MAX_S = 30;

/**
 * 줄인 뒤의 크기. 긴 변이 상한보다 크면 비율을 지켜 줄이고, 작으면 그대로 둔다(키우지 않는다).
 *
 * @returns { width, height, resized }
 */
export function targetSize(width, height, maxEdge = MAX_EDGE) {
	const longEdge = Math.max(width, height);
	if (longEdge <= maxEdge) {
		return { width, height, resized: false };
	}
	const scale = maxEdge / longEdge;
	return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)), resized: true };
}

/** 조회를 시작한 지 elapsedMs가 지났을 때, 다음 조회까지 기다릴 시간(ms). 그만 기다릴 때가 되면 null. */
export function pollDelay(elapsedMs) {
	if (elapsedMs >= POLL_GIVE_UP_MS) {
		return null;
	}
	return elapsedMs < POLL_FAST_UNTIL_MS ? POLL_FAST_MS : POLL_SLOW_MS;
}

/**
 * 완료 알림이 실패했을 때 다시 보내기까지 기다릴 시간(ms). 다시 보내지 않을 실패면 null.
 * 다시 보내는 것은 대기열이 찬 경우(503 QUEUE_FULL)뿐이다. 서버가 알려 준 Retry-After를 따른다.
 *
 * @param attempt 지금까지 다시 보낸 횟수
 */
export function retryDelay(error, attempt) {
	const queueFull = error instanceof ApiError && error.status === 503 && error.code === 'QUEUE_FULL';
	if (!queueFull || attempt >= COMPLETE_RETRIES) {
		return null;
	}
	const seconds = Math.min(Math.max(error.retryAfter ?? RETRY_AFTER_DEFAULT_S, 1), RETRY_AFTER_MAX_S);
	return seconds * 1000;
}

// 처리 실패 이유(docs/api.md "이미지 실패 이유") → 다음에 할 일을 알 수 있는 문장.
const FAILURE_MESSAGES = {
	PIXEL_LIMIT_EXCEEDED: '사진이 너무 커요. 크기를 줄여서 다시 올려 주세요.',
	UNSUPPORTED_FORMAT: 'JPEG, PNG, WebP 사진이 아니에요. 다른 형식으로 저장해서 올려 주세요.',
	DECODE_FAILED: '파일이 깨져서 열 수 없어요. 다른 사진을 올려 주세요.',
	PROCESSING_TIMEOUT: '처리가 오래 걸려 멈췄어요. 다시 올려 주세요.',
	// 무료 소재에서 가져온 사진만 이 이유로 실패한다. 다시 넣으면 서버가 새 주소로 받는다.
	DOWNLOAD_FAILED: 'Pixabay에서 사진을 내려받지 못했어요. 무료 소재에서 다시 넣어 주세요.',
};

/** 실패한 이미지에 보여 줄 문장. 이유가 없으면(서버 쪽 문제) 다시 올려 보라고 한다. */
export function failureMessage(reason) {
	return FAILURE_MESSAGES[reason] ?? '서버 문제로 처리하지 못했어요. 잠시 뒤에 다시 올려 주세요.';
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * 올릴 파일을 준비한다: 긴 변이 2048px보다 크면 줄이고, 아니면 받은 파일 그대로 쓴다.
 * - 형식은 유지한다(JPEG → JPEG, PNG → PNG, WebP → WebP). PNG를 JPEG로 바꾸면 투명한 곳이 검게 된다.
 *   브라우저가 그 형식으로 만들지 못하면(Safari의 WebP) PNG가 나온다. 올릴 때는 실제로 나온 형식과 크기를 보낸다.
 * - 줄이지 못하면(브라우저가 열지 못하는 파일) 받은 파일을 그대로 올린다. 쓸 수 있는 파일인지는 서버가 판단한다.
 * - 사진의 회전 정보(EXIF)는 브라우저가 그릴 때 반영한다. 줄인 파일은 이미 돌려진 그림이고 회전 정보가 없다.
 *
 * @returns Blob. 그 type과 size가 업로드 주소 발급에 보낼 값이다
 * @throws ApiError(400 FILE_TOO_LARGE | 415 UNSUPPORTED_MEDIA_TYPE). 서버가 줄 에러와 같은 코드를 쓴다
 */
export async function prepareFile(file) {
	if (!ACCEPTED_TYPES.includes(file.type)) {
		throw new ApiError(415, { code: 'UNSUPPORTED_MEDIA_TYPE' });
	}
	const blob = await shrink(file).catch(() => null) ?? file;
	if (blob.size > MAX_FILE_BYTES) {
		throw new ApiError(400, { code: 'FILE_TOO_LARGE' });
	}
	return blob;
}

// 줄인 파일. 줄일 필요가 없으면 null.
async function shrink(file) {
	const address = URL.createObjectURL(file);
	try {
		// 크기만 먼저 안다. <img>는 파일 머리만 읽고도 가로세로를 알려 주고(회전 정보 반영), 픽셀은 그릴 때 푼다.
		const picture = await loadPicture(address);
		const target = targetSize(picture.naturalWidth, picture.naturalHeight);
		if (!target.resized) {
			return null;
		}
		const canvas = toDom(h('canvas', { width: String(target.width), height: String(target.height) }));
		const source = await decodeSmall(file, target) ?? picture;
		canvas.getContext('2d').drawImage(source, 0, 0, target.width, target.height);
		source.close?.();
		return await new Promise((resolve, reject) => {
			canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error('인코딩 실패'))), file.type, QUALITY);
		});
	}
	finally {
		URL.revokeObjectURL(address);
	}
}

function loadPicture(address) {
	return new Promise((resolve, reject) => {
		const picture = toDom(h('img', {
			alt: '',
			decoding: 'async',
			onload: () => resolve(picture),
			onerror: () => reject(new Error('열 수 없는 파일')),
			src: address,
		}));
	});
}

// 줄이면서 푼다. 48MP 원본을 통째로 캔버스에 올리면 휴대폰 브라우저의 메모리 상한에 걸릴 수 있어서,
// 브라우저가 푸는 단계에서 바로 목표 크기로 만들게 한다(createImageBitmap의 크기 옵션).
// 이 옵션을 모르거나 회전 정보를 다르게 반영해 크기가 어긋나면 null이고, 부르는 쪽이 <img>를 그대로 그린다.
async function decodeSmall(file, target) {
	try {
		const bitmap = await createImageBitmap(file, {
			resizeWidth: target.width,
			resizeHeight: target.height,
			resizeQuality: 'high',
			imageOrientation: 'from-image',
		});
		if (bitmap.width === target.width && bitmap.height === target.height) {
			return bitmap;
		}
		bitmap.close();
		return null;
	}
	catch {
		return null;
	}
}

/**
 * 준비된 파일 하나를 올리고 처리를 맡긴다(발급 → PUT → 완료 알림). 처리 결과는 기다리지 않는다.
 * 대기열이 차 있으면(503) 서버가 알려 준 시간만큼 기다렸다가 완료 알림만 다시 보낸다.
 *
 * @param api editApi(token)
 * @param blob prepareFile의 결과
 * @param options.onStep (단계) => 화면에 알린다. 'uploading' | 'waiting'(대기열이 차서 기다리는 중)
 * @param options.wait 기다리는 함수(테스트에서 바꿔 끼운다)
 * @returns 덱 이미지 ID(상태는 PROCESSING)
 */
export async function uploadImage(api, blob, { onStep = () => {}, wait = sleep } = {}) {
	onStep('uploading');
	const { data: upload } = await api.createImageUpload(blob.type, blob.size);
	await putFile(upload.uploadUrl, blob);
	for (let attempt = 0; ; attempt++) {
		try {
			await api.completeImageUpload(upload.id);
			return upload.id;
		}
		catch (error) {
			const delay = retryDelay(error, attempt);
			if (delay === null) {
				throw error;
			}
			onStep('waiting');
			await wait(delay);
		}
	}
}

/**
 * 이미지 처리가 끝날 때까지 조회한다.
 *
 * @returns 끝난 이미지(READY나 FAILED인 API 응답). 응답의 id가 요청한 ID와 다를 수 있다
 *   (같은 덱에 같은 사진을 다시 올려 먼저 있던 이미지로 합쳐진 경우). 슬라이드에는 응답의 id를 쓴다.
 *   기다리다 멈췄으면 null(이미지는 아직 처리 중이다).
 * @throws ApiError 더 물어도 소용없는 경우만: 404(합쳐진 기록이 사라짐. 부르는 쪽이 목록을 다시 읽는다), 401(토큰이 바뀜).
 *   연결이 잠깐 끊기거나 서버가 바쁜 것은 다음 조회에서 다시 묻는다
 */
export async function waitForImage(api, imageId, { wait = sleep, now = Date.now } = {}) {
	const startedAt = now();
	for (;;) {
		const delay = pollDelay(now() - startedAt);
		if (delay === null) {
			return null;
		}
		await wait(delay);
		try {
			const { data: image } = await api.getImage(imageId);
			if (image.status === 'READY' || image.status === 'FAILED') {
				return image;
			}
		}
		catch (error) {
			if (!(error instanceof ApiError) || error.status === 404 || error.status === 401) {
				throw error;
			}
		}
	}
}
