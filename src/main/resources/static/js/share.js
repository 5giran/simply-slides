// 공유 보기: /p/{shareToken}. 재생 화면과 같고 읽기 전용이다.
// 공유 토큰은 읽기만 허용하므로 주소의 경로에 둔다(편집 토큰은 # 뒤에 둔다).

import { ApiError, getSharedDeck } from './api.js';
import { h, mount } from './dom.js';
import { imageMap } from './image-fit.js';
import { openPlayer } from './player.js';
import { button, icon } from './ui.js';

const state = {
	shareToken: decodeURIComponent(location.pathname.split('/')[2] ?? ''),
	status: 'loading', // 'loading' | 'playing' | 'not-found' | 'failed'
};

const root = document.getElementById('app');

function render() {
	mount(root, view(state));
}

function view({ status }) {
	if (status === 'loading') {
		return h('main', { class: 'notice' }, [h('p', {}, ['불러오는 중…'])]);
	}
	if (status === 'not-found') {
		return h('main', { class: 'notice' }, [
			h('h1', { class: 'dialog__title' }, ['발표자료를 찾을 수 없어요']),
			// 공유 링크를 새로 만들어 끊긴 예전 링크도 여기로 온다(서버는 없는 링크와 구분하지 않는다).
			h('p', { class: 'dialog__text' }, ['링크가 바뀌었거나 발표자료가 지워졌어요. 만든 사람에게 새 링크를 받아 주세요.']),
			h('a', { class: 'button', href: '/' }, [icon('home'), h('span', { class: 'button__label' }, ['홈으로'])]),
		]);
	}
	if (status === 'failed') {
		return h('main', { class: 'notice' }, [
			h('h1', { class: 'dialog__title' }, ['불러오지 못했어요']),
			h('p', { class: 'dialog__text' }, ['연결을 확인한 뒤 다시 시도해 주세요.']),
			button({ icon: 'refresh', label: '다시 시도', kind: 'primary', onclick: start }),
		]);
	}
	// 재생 중에는 재생 화면(player.js)이 화면 전체를 덮는다.
	return h('main', {}, []);
}

async function start() {
	state.status = 'loading';
	render();
	try {
		const { data: deck } = await getSharedDeck(state.shareToken);
		document.title = `${deck.title} · Simply Slides`;
		state.status = 'playing';
		render();
		// 종료할 곳이 없으므로 onExit를 주지 않는다(종료 버튼 없음).
		// 읽는 사람이 눌러 볼 수 있게, 가져온 사진의 출처 표기는 링크로 그린다.
		openPlayer({ slides: deck.slides, images: imageMap(deck.images), theme: deck.theme, links: true });
	}
	catch (error) {
		state.status = error instanceof ApiError && error.status === 404 ? 'not-found' : 'failed';
		render();
	}
}

start();
