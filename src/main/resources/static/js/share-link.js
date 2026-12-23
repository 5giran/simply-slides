// 내보내기의 공유 링크 줄: 복사할지 새로 만들지, 기억한 링크가 끊겼는지.
// 공유 토큰 원문은 그것을 만든 응답(덱 만들기, 공유 링크 새로 만들기)에만 들어 있고 서버에는 해시만 있다.
// 그래서 화면은 이 기기가 기억하는 값만 안다. 다른 기기에서 새로 만들면 여기서 기억한 값은 끊긴 링크가 된다.

import { ApiError } from './api.js';

/**
 * 내보내기의 공유 링크 버튼. 이 기기가 공유 토큰을 기억하면 복사, 모르면 새로 만들기다.
 * 새로 만들기에는 아래 글(note)을 두지 않는다. 휴대폰 폭에서 버튼 글자와 한 줄에 들어가지 않는다. 이유는 확인 창이 말한다.
 */
export function shareLinkChoice(shareToken) {
	return shareToken
		? { action: 'copy', label: '공유 링크 복사', note: '읽기 전용' }
		: { action: 'create', label: '공유 링크 새로 만들기' };
}

/**
 * 기억한 공유 링크를 조회했을 때의 실패가 "끊긴 링크"라는 뜻인가. 404만 그렇다(docs/api.md "공유 조회").
 * 연결이 끊겼거나 서버가 답하지 못한 것(0, 429, 5xx)으로 잊으면 살아 있는 링크를 잃는다.
 * 그러면 새로 만들게 되고, 이미 보낸 링크가 끊긴다.
 */
export function isDeadShareLink(error) {
	return error instanceof ApiError && error.status === 404;
}
