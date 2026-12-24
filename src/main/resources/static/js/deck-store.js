// 이 기기의 덱 목록. 브라우저 저장소(localStorage)에 편집 토큰과 제목을 기억한다.
// 로그인이 없어서 "내 덱"을 서버가 알 수 없다. 이 목록이 편집 링크를 기억하는 유일한 곳이다.
// 저장소는 인자로 받는다(기본값 localStorage). 테스트에서는 가짜 저장소를 넣는다.

const KEY = 'simply-slides.decks';

/** 최근에 연 덱이 앞에 오는 목록. 한 줄 = { editToken, shareToken?, title } */
export function listDecks(storage = localStorage) {
	try {
		const decks = JSON.parse(storage.getItem(KEY) ?? '[]');
		return Array.isArray(decks) ? decks : [];
	}
	catch {
		// 값이 깨졌거나 저장소를 쓸 수 없으면(사생활 보호 모드 등) 빈 목록으로 본다.
		return [];
	}
}

export function findDeck(editToken, storage = localStorage) {
	return listDecks(storage).find((deck) => deck.editToken === editToken);
}

/**
 * 덱을 목록 맨 앞에 기억한다. 이미 있으면 제목을 고치고 맨 앞으로 올린다.
 * 공유 토큰은 그것을 만든 응답(덱 만들기, 공유 링크 새로 만들기)에만 들어 있다. 편집 링크로 연 덱은 공유 토큰 없이 기억하고, 이미 아는 값은 지우지 않는다.
 */
export function rememberDeck({ editToken, shareToken, title }, storage = localStorage) {
	const known = findDeck(editToken, storage);
	const deck = { editToken, title };
	if (shareToken ?? known?.shareToken) {
		deck.shareToken = shareToken ?? known.shareToken;
	}
	save([deck, ...listDecks(storage).filter((other) => other.editToken !== editToken)], storage);
}

/** 편집 링크를 새로 만들었을 때: 예전 토큰을 새 토큰으로 바꾼다. */
export function replaceEditToken(oldToken, newToken, storage = localStorage) {
	save(listDecks(storage).map((deck) => (deck.editToken === oldToken ? { ...deck, editToken: newToken } : deck)), storage);
}

/** 공유 링크를 새로 만들었을 때: 새 공유 토큰을 기억한다. 덱을 다시 연 것이 아니라서 목록의 순서는 그대로다. */
export function rememberShareToken(editToken, shareToken, storage = localStorage) {
	save(listDecks(storage).map((deck) => (deck.editToken === editToken ? { ...deck, shareToken } : deck)), storage);
}

/** 기억한 공유 링크가 끊겼을 때(다른 기기에서 새로 만듦): 공유 토큰만 잊는다. 덱은 목록에 남는다. */
export function forgetShareToken(editToken, storage = localStorage) {
	save(listDecks(storage).map((deck) => (deck.editToken === editToken ? { editToken: deck.editToken, title: deck.title } : deck)), storage);
}

export function forgetDeck(editToken, storage = localStorage) {
	save(listDecks(storage).filter((deck) => deck.editToken !== editToken), storage);
}

function save(decks, storage) {
	try {
		storage.setItem(KEY, JSON.stringify(decks));
	}
	catch {
		// 저장하지 못해도 화면은 계속 쓴다. 편집 링크는 주소창에 남아 있다.
	}
}
