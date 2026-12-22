// 무료 소재(Pixabay) 검색: 검색 상태를 다루는 순수 함수와, 이미지 패널에 그릴 트리.
// 서버가 Pixabay를 대신 부른다(docs/api.md "무료 소재"). 화면은 검색어와 쪽 번호만 보내고, 고른 사진은 ID만 보낸다.
// 상태를 바꾸고 서버와 이야기하는 일은 edit.js가 한다.
//
// Pixabay가 준 글자와 주소는 믿지 않는다.
// - 작가 이름은 문자열 자식으로만 넣는다(toDom이 텍스트 노드로 만든다).
// - 링크는 https://pixabay.com/ 으로 시작할 때만 href에 넣는다(image-fit.js pixabayLink).
// - 미리보기 주소는 <img>의 src로만 쓴다. 저장하지 않고 슬라이드에도 쓰지 않는다(약관이 허락하는 것은 검색 결과를 잠깐 보여 주는 것까지다).

import { ApiError, errorMessage } from './api.js';
import { h } from './dom.js';
import { pixabayLink } from './image-fit.js';
import { failureMessage } from './image-upload.js';
import { button } from './ui.js';

// 서버가 한 쪽에 주는 장수와 받는 쪽 번호의 끝(docs/api.md). 전체 장수는 내려오지 않아서 이 둘로 끝을 안다.
const PAGE_SIZE = 20;
const MAX_PAGE = 25;
/** 서버가 받는 검색어 길이(앞뒤 공백을 뺀 뒤). 입력 칸이 이 길이에서 멈춘다. */
export const MAX_QUERY_LENGTH = 100;

// "Pixabay 제공" 링크가 가는 곳. 검색 결과를 보여 줄 때 어디서 온 사진인지 알리는 것이 약관의 조건이다.
const PIXABAY_HOME = 'https://pixabay.com/';
// 미리보기를 받아도 되는 곳. 서버의 CSP(img-src)가 열어 둔 두 출처와 같다.
const PREVIEW_ORIGINS = ['https://cdn.pixabay.com/', 'https://pixabay.com/'];

/**
 * 검색 상태의 처음 모양. 편집 화면의 상태 객체(state.stock)에 들어간다.
 * 패널을 닫아도 남는다. 다시 열어 [무료 소재]를 누르면 보던 결과와 위치로 돌아간다.
 * 메모리에만 둔다(새로 고치면 사라진다). 미리보기 주소는 24시간짜리라 브라우저 저장소에 두지 않는다.
 */
export function newStockState() {
	return {
		open: false, // 패널이 검색을 보여 주는 중인가([무료 소재] 버튼이 눌린 상태)
		query: '', // 마지막으로 보낸 검색어
		loading: false, // 응답을 기다리는 중인가
		photos: [], // 지금까지 받은 사진(쪽을 이어 붙인 것)
		page: 0, // 마지막으로 받은 쪽. 0이면 아직 받은 결과가 없다
		end: false, // 마지막 쪽까지 받았는가
		problem: null, // 마지막 요청이 안 된 사정: { kind: 'unavailable' | 'rate-limited' | 'offline' | 'too-long' | 'failed', retryAfter }
		scrollTop: 0, // 결과를 보던 위치(패널의 스크롤)
		imported: new Map(), // 이번에 화면을 연 뒤 가져온 사진: Pixabay 사진 ID → 덱 이미지 ID. 같은 사진을 다시 고르면 다시 받지 않는다
	};
}

/** 검색어를 다듬는다: 앞뒤 공백을 빼고 이어진 공백을 하나로. 서버도 같은 정리를 한다. */
export function normalizeQuery(text) {
	return String(text ?? '').trim().replace(/\s+/g, ' ');
}

/** 서버가 같은 검색으로 보는 검색어인가(대소문자만 다른 것 포함). 같으면 받은 결과를 그대로 두고 다시 보내지 않는다. */
export function sameQuery(a, b) {
	return normalizeQuery(a).toLowerCase() === normalizeQuery(b).toLowerCase();
}

/**
 * 방금 받은 쪽이 마지막인가. 서버는 전체 장수를 주지 않는다.
 * 20장보다 적게 왔으면 더 없고, 25쪽은 서버가 받는 마지막 쪽이다.
 */
export function isLastPage(count, page) {
	return count < PAGE_SIZE || page >= MAX_PAGE;
}

/** 새 검색을 보낸 직후의 상태: 앞 검색의 결과는 비운다. */
export function searchStarted(stock, query) {
	return { ...stock, query, loading: true, photos: [], page: 0, end: false, problem: null, scrollTop: 0 };
}

/** 다음 쪽을 보낸 직후의 상태: 받은 사진은 그대로 둔다. */
export function moreStarted(stock) {
	return { ...stock, loading: true, problem: null };
}

/**
 * 검색 응답을 반영한 상태.
 * - available이 false면 "지금은 검색할 수 없음"이다(200으로 온다). 받아 둔 사진은 그대로 둔다
 * - 사진은 뒤에 이어 붙인다. 쪽 사이에 같은 사진이 또 오면 한 번만 둔다
 *
 * @param page 보낸 쪽 번호
 * @param result 응답 본문 { available, photos }
 */
export function searchFinished(stock, page, result) {
	if (result?.available !== true) {
		return { ...stock, loading: false, problem: { kind: 'unavailable', retryAfter: null } };
	}
	const received = Array.isArray(result.photos) ? result.photos : [];
	const known = new Set(stock.photos.map((photo) => photo.id));
	return {
		...stock,
		loading: false,
		problem: null,
		photos: [...stock.photos, ...received.filter((photo) => Number.isInteger(photo?.id) && !known.has(photo.id))],
		page,
		end: isLastPage(received.length, page),
	};
}

/** 검색 요청이 에러로 끝났을 때의 상태. 받아 둔 사진은 그대로 둔다. */
export function searchFailed(stock, error) {
	return { ...stock, loading: false, problem: searchProblem(error) };
}

function searchProblem(error) {
	if (error instanceof ApiError) {
		if (error.status === 0) {
			return { kind: 'offline', retryAfter: null };
		}
		if (error.code === 'RATE_LIMITED') {
			return { kind: 'rate-limited', retryAfter: error.retryAfter };
		}
		if (error.code === 'VALIDATION_FAILED') {
			return { kind: 'too-long', retryAfter: null };
		}
	}
	return { kind: 'failed', retryAfter: null };
}

const afterSeconds = (seconds) => (seconds ? `${seconds}초` : '잠시');

/**
 * 검색 상태 → 결과 자리에 보여 줄 문장 하나. 보여 줄 말이 없으면 null(사진이 있고 더 볼 것도 있다).
 * "지금은 검색할 수 없음"과 "결과가 없음"은 다른 문장이다. 앞의 것은 기다리거나 사진을 올리면 되고, 뒤의 것은 검색어를 바꾸면 된다.
 */
export function searchMessage(stock) {
	if (stock.loading && stock.photos.length === 0) {
		return '검색하고 있어요.';
	}
	if (stock.problem) {
		switch (stock.problem.kind) {
			case 'unavailable': return '지금은 무료 소재를 검색할 수 없어요. 잠시 뒤에 다시 검색하거나 사진을 직접 올려 주세요.';
			case 'rate-limited': return `검색을 짧은 시간에 여러 번 했어요. ${afterSeconds(stock.problem.retryAfter)} 뒤에 다시 검색해 주세요.`;
			case 'offline': return '서버에 연결하지 못했어요. 연결을 확인하고 다시 검색해 주세요.';
			case 'too-long': return `검색어는 ${MAX_QUERY_LENGTH}자까지 쓸 수 있어요. 줄여서 다시 검색해 주세요.`;
			default: return '검색하지 못했어요. 잠시 뒤에 다시 검색해 주세요.';
		}
	}
	if (stock.loading) {
		return null;
	}
	if (stock.page === 0) {
		return '찾을 사진을 검색해 보세요. 한글과 영어 모두 돼요.';
	}
	if (stock.photos.length === 0) {
		return `"${stock.query}"에 맞는 사진이 없어요. 검색어를 바꿔 보세요.`;
	}
	return stock.end ? '마지막 사진까지 봤어요.' : null;
}

/**
 * 가져오기(넣기) 요청이 거절됐을 때 보여 줄 문장. 가져오기에서만 다르게 말할 것만 여기서 정하고 나머지는 공통 문장을 쓴다.
 * 어느 경우에도 덱 이미지는 생기지 않았다(docs/api.md "가져오기 실패").
 */
export function importErrorMessage(error) {
	if (error instanceof ApiError) {
		switch (error.code) {
			case 'NOT_FOUND': return '이 사진은 Pixabay에서 내려갔어요. 다른 사진을 골라 주세요.';
			case 'STOCK_UNAVAILABLE': return `지금은 사진을 가져올 수 없어요. ${afterSeconds(error.retryAfter)} 뒤에 다시 눌러 주세요.`;
			case 'QUEUE_FULL': return '지금 처리할 사진이 많아요. 잠시 뒤에 다시 눌러 주세요.';
			case 'RATE_LIMITED': return `사진을 짧은 시간에 여러 번 가져왔어요. ${afterSeconds(error.retryAfter)} 뒤에 다시 눌러 주세요.`;
			case 'DECK_LIMIT_EXCEEDED': return '이 발표자료의 사진이 300장이라 더 넣을 수 없어요. 쓰지 않는 사진을 지운 뒤에 다시 눌러 주세요.';
			default:
		}
	}
	return errorMessage(error);
}

/**
 * 202 뒤에 처리가 실패로 끝났을 때(FAILED) 크게 보는 창에 보여 줄 문장.
 * 내려받기 실패는 다시 누르면 서버가 새 주소로 받는다. 그 밖의 이유는 올린 사진과 같은 문장을 쓴다.
 */
export function importFailureMessage(reason) {
	return reason === 'DOWNLOAD_FAILED' ? 'Pixabay에서 사진을 내려받지 못했어요. [넣기]를 다시 눌러 주세요.' : failureMessage(reason);
}

/** 미리보기 주소는 Pixabay의 두 출처에서 온 것만 쓴다. 다른 주소는 CSP가 막기 전에 여기서 버린다. */
function previewAddress(value) {
	return typeof value === 'string' && !/\s/.test(value) && PREVIEW_ORIGINS.some((origin) => value.startsWith(origin)) ? value : null;
}

/**
 * 검색 결과의 미리보기 <img>(트리). 격자와 크게 보기가 함께 쓴다. 쓸 수 있는 주소가 없으면 null.
 * 큰 주소(640px, 24시간 뒤 죽는다)를 먼저 쓰고, 받지 못하면 작은 주소(150px, 수명 없음)로 바꾼다(useFallback).
 * 서버의 캐시도 24시간이라, 받은 큰 주소가 이미 죽어 있을 수 있다.
 * 격자도 큰 주소를 쓰는 이유: 3열 격자의 한 칸이 휴대폰에서 약 320px(108px × 배율 3)이라 150px는 흐리다(docs/spec.md).
 *
 * @param options.lazy 화면에 가까워질 때 받는다(격자). 한 쪽 20장을 한꺼번에 받지 않는다
 * @param options.sized 가로세로를 적어 파일이 오기 전에 자리를 잡는다(크게 보기). width·height는 큰 주소의 크기다
 */
export function previewImage(photo, className, { lazy = false, sized = false } = {}) {
	const large = previewAddress(photo.previewUrl);
	const small = previewAddress(photo.thumbnailUrl);
	if (large === null && small === null) {
		return null;
	}
	const known = sized && Number.isInteger(photo.width) && Number.isInteger(photo.height) && photo.width > 0 && photo.height > 0;
	return h('img', {
		class: className,
		alt: '',
		src: large ?? small,
		'data-fallback': large !== null && small !== null ? small : null,
		width: known ? photo.width : null,
		height: known ? photo.height : null,
		loading: lazy ? 'lazy' : null,
		decoding: 'async',
		draggable: 'false',
		onerror: useFallback,
	});
}

/** 미리보기 <img>의 onerror에 건다. 큰 주소를 받지 못했으면 작은 주소로 한 번만 바꾼다. */
export function useFallback(event) {
	const image = event.currentTarget;
	const fallback = image.getAttribute('data-fallback');
	if (fallback) {
		image.removeAttribute('data-fallback');
		image.src = fallback;
	}
}

function authorOf(photo) {
	return typeof photo.authorName === 'string' ? photo.authorName.trim() : '';
}

// 새 창으로 여는 바깥 링크. 열린 쪽이 이 창을 건드리거나(noopener) 어디서 왔는지 알지(noreferrer) 못하게 한다.
// 주소가 검사를 통과하지 못하면 글자만 돌려준다.
function outsideLink(text, address) {
	return pixabayLink(address) === null
		? text
		: h('a', { class: 'text-link', href: address, target: '_blank', rel: 'noopener noreferrer' }, [text]);
}

/**
 * 검색어 입력 줄(트리). 패널을 열 때 한 번만 그리고 다시 그리지 않는다(edit.js).
 * 치는 중에 다시 그려지면 조합 중인 한글이 끊기고 휴대폰의 자판이 내려간다.
 * [검색]은 대화상자 폼의 제출 버튼이다. 자판의 검색 키(Enter)도 브라우저가 이 버튼으로 보내 준다.
 * 글자를 칠 때마다 보내지 않는다. 보낸 검색은 IP별 횟수(1분 30회)와 Pixabay 한도를 쓴다.
 */
export function stockSearchView(query) {
	return h('div', { class: 'stock-search', role: 'search' }, [
		h('input', {
			class: 'input',
			type: 'search',
			name: 'stock-query',
			value: query,
			'aria-label': '무료 소재 검색어',
			placeholder: '예: 노란 꽃, mountain',
			maxlength: String(MAX_QUERY_LENGTH),
			autocomplete: 'off',
			autocapitalize: 'off',
			spellcheck: 'false',
			enterkeyhint: 'search',
		}),
		button({ type: 'submit', value: 'stock-search', icon: 'search', label: '검색' }),
	]);
}

/**
 * 검색 결과(트리): "Pixabay 제공" 링크 + 사진 격자(사진 + 작가 이름) + 상태 문장 + [더 보기].
 *
 * @param stock 검색 상태(newStockState의 모양)
 * @param actions { preview(photo), more() }
 */
export function stockResultsView(stock, actions) {
	const message = searchMessage(stock);
	const filled = stock.photos.length > 0;
	return h('div', { class: 'stock-results' }, [
		// 검색 결과를 보여 주는 곳에는 어디서 온 사진인지 알린다(Pixabay 약관의 조건). 결과보다 먼저 보이게 위에 둔다.
		h('p', { class: 'image-panel__label' }, [outsideLink('Pixabay 제공', PIXABAY_HOME)]),
		filled && h('ul', { class: 'image-grid' }, stock.photos.map((photo) => h('li', {}, [stockTile(photo, actions)]))),
		message && h('p', { class: filled ? 'image-panel__label' : 'empty', role: 'status' }, [message]),
		// 다음 쪽은 눌렀을 때만 받는다(스크롤만으로 Pixabay 한도를 쓰지 않는다).
		// 받는 동안에도 버튼을 끄지 않고 누르기만 무시한다. 끄면 키보드로 쓰는 사람의 포커스가 사라진다.
		filled && !stock.end && button({
			icon: 'plus',
			label: stock.loading ? '불러오는 중…' : '더 보기',
			class: 'button--wide',
			'aria-disabled': String(stock.loading),
			'data-key': 'stock-more',
			onclick: actions.more,
		}),
	]);
}

// 검색 결과의 사진 한 장: 사진 + 작가 이름. 누르면 크게 보는 창이 열린다(바로 넣지 않는다).
function stockTile(photo, actions) {
	const author = authorOf(photo);
	return h('button', {
		type: 'button',
		class: 'stock-tile',
		'aria-label': author === '' ? '사진 크게 보기' : `${author}의 사진 크게 보기`,
		'data-key': `stock-${photo.id}`,
		onclick: () => actions.preview(photo),
	}, [
		h('span', { class: 'stock-tile__photo' }, [previewImage(photo, 'stock-tile__img', { lazy: true })]),
		h('span', { class: 'stock-tile__author' }, [author === '' ? 'Pixabay' : author]),
	]);
}

/**
 * 크게 보는 창의 본문(트리): 사진 + 작가와 사진 페이지 링크 + 안내 문장 + [넣기].
 *
 * @param flow { step: 'idle' | 'working' | 'failed', message, canInsert }
 *   - working: 가져오는 중. 버튼을 끈다(같은 사진을 연달아 누르지 못한다)
 *   - failed: message에 이유가 있다. 다시 누를 수 있다
 *   - canInsert: 사진을 넣을 곳이 있는가(지금 장의 칸, 칸이 없는 장이면 바로 뒤의 새 사진 꽉 장).
 *     고르는 사이에 그 장이 없어졌을 때만 false다. 넣을 수 없다고 알리고 버튼을 끈다
 * @param actions { insert() }
 */
export function stockPreviewView(photo, { step, message = null, canInsert }, actions) {
	const author = authorOf(photo);
	const working = step === 'working';
	return h('div', { class: 'stock-preview' }, [
		previewImage(photo, 'stock-preview__img', { sized: true }),
		h('p', { class: 'image-panel__label' }, [
			...(author === '' ? [] : ['사진: ', outsideLink(author, photo.authorUrl), ' · ']),
			outsideLink('Pixabay에서 보기', photo.sourceUrl),
		]),
		h('p', { class: 'dialog__text', role: 'status' }, [previewNote(author, { step, message, canInsert })]),
		button({
			icon: 'check',
			label: working ? '가져오는 중…' : '넣기',
			kind: 'primary',
			class: 'button--wide',
			disabled: working || !canInsert,
			'data-key': 'insert',
			onclick: actions.insert,
		}),
	]);
}

function previewNote(author, { step, message, canInsert }) {
	if (!canInsert) {
		return '사진을 넣을 장을 찾지 못했어요. 이 창과 이미지 창을 닫고 다시 열어 주세요.';
	}
	if (step === 'failed') {
		return message;
	}
	if (step === 'working') {
		return '사진을 가져오고 있어요. 끝나면 슬라이드에 들어가요.';
	}
	return `넣으면 슬라이드 구석에 "Image ${author === '' ? '' : `by ${author} `}from Pixabay"가 함께 표시돼요.`;
}
