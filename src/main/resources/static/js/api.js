// 서버 REST API 호출(docs/api.md). 화면은 이 모듈로만 서버와 이야기한다.
// - 편집 토큰은 Authorization 헤더로만 보낸다. 주소(경로·쿼리)에 넣지 않고 기록하지도 않는다.
// - 수정 요청은 If-Match에 덱 버전(조회·수정 응답의 ETag)을 보낸다. 버전이 다르면 서버가 412를 준다.
// - 에러는 Problem Details의 code로 구분한다. 문장(detail)으로 분기하지 않는다.

export class ApiError extends Error {

	constructor(status, problem = {}) {
		super(problem.detail ?? `HTTP ${status}`);
		this.status = status; // 0이면 서버에 닿지 못한 것
		this.code = problem.code;
		this.violations = problem.violations ?? [];
	}

}

async function request(method, path, { token, ifMatch, body } = {}) {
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
		});
	}
	catch {
		throw new ApiError(0);
	}
	if (!response.ok) {
		// 프레임워크가 만든 에러에는 본문이나 code가 없을 수 있다. 그때는 HTTP 상태만 남는다.
		throw new ApiError(response.status, await response.json().catch(() => ({})));
	}
	return {
		data: response.status === 204 ? null : await response.json(),
		etag: response.headers.get('ETag'),
	};
}

/** 덱 만들기. 응답의 편집 토큰·공유 토큰 원문은 이때 한 번만 온다. */
export function createDeck(title, coverTitle) {
	return request('POST', '/api/decks', { body: { title, coverTitle } });
}

/** 공유 조회(읽기 전용). 브라우저 캐시가 ETag를 기억했다가 If-None-Match로 다시 묻는다(바뀌지 않았으면 304). */
export function getSharedDeck(shareToken) {
	return request('GET', `/api/p/${encodeURIComponent(shareToken)}`);
}

/** 편집 토큰 하나 = 덱 하나. 이 토큰으로 할 수 있는 요청들. etag는 지금 덱 버전이다. */
export function editApi(token) {
	return {
		getDeck: () => request('GET', '/api/deck', { token }),
		renameDeck: (etag, title) => request('PATCH', '/api/deck', { token, ifMatch: etag, body: { title } }),
		rotateEditToken: () => request('POST', '/api/deck/edit-token', { token }),
		addSlide: (etag, slide) => request('POST', '/api/deck/slides', { token, ifMatch: etag, body: slide }),
		replaceSlide: (etag, slideId, slide) => request('PUT', `/api/deck/slides/${slideId}`, { token, ifMatch: etag, body: slide }),
		deleteSlide: (etag, slideId) => request('DELETE', `/api/deck/slides/${slideId}`, { token, ifMatch: etag }),
		moveSlide: (etag, slideId, position) => request('PUT', `/api/deck/slides/${slideId}/position`, { token, ifMatch: etag, body: { position } }),
	};
}

// 화면에 보여 줄 문장. code가 없으면 HTTP 상태로 고른다.
const MESSAGES = {
	VALIDATION_FAILED: '입력한 내용을 다시 확인해 주세요.',
	LAYOUT_RULE_VIOLATION: '이 레이아웃에서 꼭 필요한 칸이 비어 있어요.',
	TEAM_MEMBER_LIMIT: '구성원은 한 장에 6명까지예요.',
	COVER_SLIDE_LOCKED: '앞표지와 뒷표지는 옮기거나 지울 수 없어요.',
	DECK_LIMIT_EXCEEDED: '슬라이드는 덱 하나에 100장까지예요.',
	INVALID_TOKEN: '이 편집 링크는 쓸 수 없어요.',
	NOT_FOUND: '찾을 수 없어요. 이미 지워졌을 수 있어요.',
	VERSION_CONFLICT: '다른 곳에서 수정되어 최신 내용으로 다시 불러왔어요. 방금 고친 내용은 저장되지 않았어요.',
	RATE_LIMITED: '요청이 너무 많아요. 잠시 뒤에 다시 해 주세요.',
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
