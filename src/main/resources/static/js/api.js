// 서버 REST API 호출(docs/api.md). 화면은 이 모듈로만 서버와 이야기한다.
// - 편집 토큰은 Authorization 헤더로만 보낸다. 주소(경로·쿼리)에 넣지 않고 기록하지도 않는다.
// - 수정 요청은 If-Match에 덱 버전(조회·수정 응답의 ETag)을 보낸다. 버전이 다르면 서버가 412를 준다.
// - 에러는 Problem Details의 code로 구분한다. 문장(detail)으로 분기하지 않는다.

export class ApiError extends Error {

	constructor(status, problem = {}, retryAfter = null) {
		super(problem.detail ?? `HTTP ${status}`);
		this.status = status; // 0이면 서버에 닿지 못한 것
		this.code = problem.code;
		this.violations = problem.violations ?? [];
		this.retryAfter = retryAfter; // Retry-After 헤더(초). 없으면 null
	}

}

async function request(method, path, { token, ifMatch, body, signal } = {}) {
	const headers = {};
	if (token) {
		headers.Authorization = `Bearer ${token}`;
	}
	if (ifMatch) {
		headers['If-Match'] = ifMatch;
	}
	if (body !== undefined) {
		headers['Content-Type'] = 'application/json';
	}

	let response;
	try {
		response = await fetch(path, {
			method,
			headers,
			body: body === undefined ? undefined : JSON.stringify(body),
			referrerPolicy: 'no-referrer',
			signal,
		});
	}
	catch {
		// 연결하지 못했거나, signal이 그만두라고 했다(기다리는 시간이 지남).
		throw new ApiError(0);
	}
	if (!response.ok) {
		// 프레임워크가 만든 에러에는 본문이나 code가 없을 수 있다. 그때는 HTTP 상태만 남는다.
		throw new ApiError(response.status, await response.json().catch(() => ({})), retryAfterSeconds(response));
	}
	return {
		data: response.status === 204 ? null : await response.json(),
		etag: response.headers.get('ETag'),
	};
}

// Retry-After는 초(숫자)로만 읽는다. 날짜 형식이거나 없으면 null이고, 기다릴 시간은 부르는 쪽이 정한다.
function retryAfterSeconds(response) {
	const value = response.headers.get('Retry-After');
	return value !== null && /^\d+$/.test(value.trim()) ? Number(value) : null;
}

/**
 * 파일을 저장소로 바로 올린다(presigned URL에 PUT). 서버 API가 아니라서 request()를 쓰지 않는다.
 * - 주소는 업로드 주소 발급 응답의 uploadUrl만 쓴다.
 * - Authorization 헤더를 붙이지 않는다. 편집 토큰이 저장소로 나가면 안 되고, 주소의 서명이 곧 권한이다.
 * - Content-Type과 본문 크기는 발급을 요청할 때 보낸 값과 같아야 한다(다르면 저장소가 403).
 *   그래서 발급 요청도 이 blob의 type과 size로 한다.
 */
export async function putFile(uploadUrl, blob) {
	let response;
	try {
		response = await fetch(uploadUrl, {
			method: 'PUT',
			headers: { 'Content-Type': blob.type },
			body: blob,
			credentials: 'omit',
			referrerPolicy: 'no-referrer',
		});
	}
	catch {
		throw new ApiError(0);
	}
	if (!response.ok) {
		throw new ApiError(response.status, { code: 'UPLOAD_REJECTED' });
	}
}

/** 덱 만들기. 응답의 편집 토큰·공유 토큰 원문은 이때 한 번만 온다(공유 토큰은 편집 화면에서 새로 만들 수 있다). */
export function createDeck(title, coverTitle) {
	return request('POST', '/api/decks', { body: { title, coverTitle } });
}

/**
 * 메모로 덱 초안 만들기. 응답은 덱 만들기와 같은 모양이고, 토큰 원문도 이때 한 번만 온다.
 * 서버가 LLM을 부르고 끝까지 기다렸다 답하는 요청이다. 화면은 waitMs까지만 기다린다(값은 memo-draft.js).
 * 그만 기다려도 서버의 요청은 끝까지 간다. 그 사이에 덱이 만들어졌다면 화면은 그 덱의 토큰을 받지 못한다.
 */
export function createDraft(memo, waitMs) {
	return request('POST', '/api/decks/draft', { body: { memo }, signal: AbortSignal.timeout(waitMs) });
}

/** 공유 조회(읽기 전용). 브라우저 캐시가 ETag를 기억했다가 If-None-Match로 다시 묻는다(바뀌지 않았으면 304). */
export function getSharedDeck(shareToken) {
	return request('GET', `/api/p/${encodeURIComponent(shareToken)}`);
}

/** PDF 인쇄용 조회. 렌더링 토큰은 한 번만 쓸 수 있어서, 이 요청은 한 번만 성공한다. */
export function getPrintDeck(renderToken) {
	return request('GET', '/api/print', { token: renderToken });
}

/** 편집 토큰 하나 = 덱 하나. 이 토큰으로 할 수 있는 요청들. etag는 지금 덱 버전이다. */
export function editApi(token) {
	return {
		getDeck: () => request('GET', '/api/deck', { token }),
		renameDeck: (etag, title) => request('PATCH', '/api/deck', { token, ifMatch: etag, body: { title } }),
		// 테마 바꾸기. 제목과 같은 요청이고 보낸 칸만 바뀐다. 목록에 없는 이름은 서버가 400으로 거절한다.
		changeTheme: (etag, theme) => request('PATCH', '/api/deck', { token, ifMatch: etag, body: { theme } }),
		rotateEditToken: () => request('POST', '/api/deck/edit-token', { token }),
		// 공유 링크 새로 만들기. 덱 버전을 올리지 않으므로 If-Match가 없다. 새 공유 토큰 원문은 이 응답에 한 번만 온다.
		rotateShareToken: () => request('POST', '/api/deck/share-token', { token }),
		addSlide: (etag, slide) => request('POST', '/api/deck/slides', { token, ifMatch: etag, body: slide }),
		replaceSlide: (etag, slideId, slide) => request('PUT', `/api/deck/slides/${slideId}`, { token, ifMatch: etag, body: slide }),
		deleteSlide: (etag, slideId) => request('DELETE', `/api/deck/slides/${slideId}`, { token, ifMatch: etag }),
		moveSlide: (etag, slideId, position) => request('PUT', `/api/deck/slides/${slideId}/position`, { token, ifMatch: etag, body: { position } }),
		// 글 다듬기. 서버가 저장된 글을 읽어 제안만 돌려준다(본문 없음, If-Match 없음). 화면은 waitMs까지만 기다린다.
		polishSlide: (slideId, waitMs) => request('POST', `/api/deck/slides/${slideId}/polish`, { token, signal: AbortSignal.timeout(waitMs) }),
		// 이미지. 올리기와 처리는 덱 버전을 올리지 않으므로 If-Match가 없다. 삭제만 덱 버전을 올린다.
		listImages: () => request('GET', '/api/deck/images', { token }),
		createImageUpload: (contentType, size) => request('POST', '/api/deck/images/uploads', { token, body: { contentType, size } }),
		completeImageUpload: (imageId) => request('POST', `/api/deck/images/${imageId}/complete`, { token }),
		getImage: (imageId) => request('GET', `/api/deck/images/${imageId}`, { token }),
		deleteImage: (etag, imageId) => request('DELETE', `/api/deck/images/${imageId}`, { token, ifMatch: etag }),
		// 무료 소재(Pixabay). 서버가 대신 부른다. 검색은 실패해도 200이고 본문의 available로 구분한다.
		// 가져오기는 사진 ID만 보낸다(주소와 작가는 서버가 Pixabay에서 받는다). 202 뒤는 올린 사진과 같이 getImage로 결과를 묻는다.
		searchStockPhotos: (query, page) => request('GET', `/api/stock-photos?query=${encodeURIComponent(query)}&page=${page}`, { token }),
		importStockPhoto: (photoId) => request('POST', '/api/deck/images/pixabay', { token, body: { photoId } }),
		// PDF. 서버가 지금 저장된 덱 버전으로 만든다(If-Match 없음). 응답이 READY면 바로 받을 수 있고, 아니면 작업을 조회한다.
		requestPdf: () => request('POST', '/api/deck/pdf', { token }),
		getPdf: (jobId) => request('GET', `/api/deck/pdf/${jobId}`, { token }),
	};
}

/**
 * 슬라이드가 쓰는 사진을 지우려 할 때의 안내.
 * 화면이 보내기 전에 알아채면 어느 장인지(1부터) 붙이고, 서버의 409(IMAGE_IN_USE)에는 장 번호 없이 같은 문장을 쓴다.
 */
export function imageInUseMessage(slideNumbers = []) {
	const where = slideNumbers.length > 0 ? `${slideNumbers.map((number) => `${number}번째`).join(', ')} 장에서` : '슬라이드에서';
	return `${where} 쓰는 사진이라 지울 수 없어요. 그 장에서 사진을 빼거나 바꾼 뒤에 지워 주세요.`;
}

// 화면에 보여 줄 문장. code가 없으면 HTTP 상태로 고른다.
const MESSAGES = {
	VALIDATION_FAILED: '입력한 내용을 다시 확인해 주세요.',
	LAYOUT_RULE_VIOLATION: '이 레이아웃에서 꼭 필요한 칸이 비어 있어요.',
	TEAM_MEMBER_LIMIT: '구성원은 한 장에 6명까지예요.',
	COVER_SLIDE_LOCKED: '앞표지와 뒷표지는 옮기거나 지울 수 없어요.',
	DECK_LIMIT_EXCEEDED: '덱 하나에 슬라이드는 100장, 사진은 300장까지예요.',
	INVALID_IMAGE_REFERENCE: '이 발표자료에 없는 사진이에요. 사진을 다시 골라 주세요.',
	INVALID_CROP: '사진의 보일 위치를 저장하지 못했어요. 다시 골라 주세요.',
	FILE_TOO_LARGE: '20MB보다 큰 사진은 올릴 수 없어요. 크기를 줄여서 다시 올려 주세요.',
	UNSUPPORTED_MEDIA_TYPE: 'JPEG, PNG, WebP 사진만 올릴 수 있어요.',
	UPLOAD_NOT_FOUND: '사진이 올라가지 않았어요. 다시 올려 주세요.',
	UPLOAD_REJECTED: '사진을 올리지 못했어요. 다시 올려 주세요.',
	QUEUE_FULL: '지금 처리할 사진이 많아요. 잠시 뒤에 다시 올려 주세요.',
	STOCK_UNAVAILABLE: '지금은 무료 소재를 가져올 수 없어요. 잠시 뒤에 다시 해 주세요.',
	INVALID_TOKEN: '이 편집 링크는 쓸 수 없어요.',
	NOT_FOUND: '찾을 수 없어요. 이미 지워졌을 수 있어요.',
	IMAGES_PROCESSING: '처리 중인 사진이 있어요. 처리가 끝난 뒤에 다시 해 주세요.',
	IMAGE_IN_USE: imageInUseMessage(),
	VERSION_CONFLICT: '다른 곳에서 수정되어 최신 내용으로 다시 불러왔어요. 방금 고친 내용은 저장되지 않았어요.',
	RATE_LIMITED: '요청이 너무 많아요. 잠시 뒤에 다시 해 주세요.',
	SERVICE_UNAVAILABLE: '지금은 서버가 요청을 처리할 수 없어요. 잠시 뒤에 다시 해 주세요.',
};

export function errorMessage(error) {
	if (error instanceof ApiError) {
		if (error.status === 0) {
			return '서버에 연결하지 못했어요. 연결을 확인해 주세요.';
		}
		return MESSAGES[error.code] ?? `요청을 처리하지 못했어요. (${error.status})`;
	}
	return '문제가 생겼어요. 새로 고침해 주세요.';
}
