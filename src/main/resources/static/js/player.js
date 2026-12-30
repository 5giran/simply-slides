// 재생 화면: 한 장씩 넘기기 ↔ 모든 슬라이드 세로 스크롤.
// 편집 화면의 [재생]과 공유 보기(/p/{shareToken})가 이 모듈 하나를 함께 쓴다. 읽기만 하고 서버로는 아무것도 보내지 않는다.
// 슬라이드는 편집 화면과 같은 그리기 모듈(slide-render.js)로 그린다.

import { h, mount, toDom } from './dom.js';
import { slideImages, slideTree } from './slide-render.js';
import { replaceSlide, slideTurner } from './slide-turn.js';
import { swipeDirection } from './swipe.js';
import { button, closeDialog, openDialog } from './ui.js';

// 스크롤 보기에서 시작하는 장의 앞뒤 이만큼은 처음부터 그린다. 그 밖의 장은 화면에 가까워질 때 그린다.
const EAGER_PAGES = 1;
// 한 장씩 보기에서 미리 받아 둘 다음 장의 수. 넘겼을 때 이미지가 이미 와 있게 한다.
const PRELOAD_PAGES = 2;

/** 장을 delta만큼 넘긴 순서. 첫 장과 마지막 장을 넘어가지 않는다. */
export function stepIndex(index, delta, count) {
	return Math.min(Math.max(index + delta, 0), count - 1);
}

/**
 * 편집 화면에서 재생을 시작할 장. 첫 장을 보고 있으면 묻지 않는다.
 *
 * @param ask 어디부터 볼지 묻는 창(openDialog)
 * @returns 시작할 장의 순서. 창을 닫았으면 null
 */
export async function askStart(index, ask = openDialog) {
	if (index === 0) {
		return 0;
	}
	const answer = await ask({
		title: '어디부터 재생할까요?',
		sheet: true,
		body: [
			h('div', { class: 'dialog__list' }, [
				button({ icon: 'play', label: '처음부터', kind: 'primary', class: 'button--wide', autofocus: true, onclick: (event) => closeDialog(event, 'first') }),
				button({ icon: 'single', label: '이 장부터', note: `${index + 1}번째 장`, class: 'button--wide', onclick: (event) => closeDialog(event, 'current') }),
			]),
		],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	return { first: 0, current: index }[answer] ?? null;
}

// 한 장씩 보기에서 지금 장에 딸린 것. 처음 그릴 때(playerView)와 넘길 때(showPlayerPage)가 같은 값을 쓴다.
function page({ slides, images = null, index }) {
	return {
		count: `${index + 1} / ${slides.length}`,
		first: index === 0,
		last: index === slides.length - 1,
		// 다음 1~2장의 이미지를 보이지 않는 곳에 먼저 넣어 둔다. 그 장이 그릴 <img>와 주소·sizes가 같아서
		// 브라우저가 같은 파일을 고르고, 넘겼을 때는 이미 받아 둔 파일을 쓴다.
		preload: slides.slice(index + 1, index + 1 + PRELOAD_PAGES).flatMap((slide) => slideImages(slide, { images })),
	};
}

/** 한 장씩 보기에서 넘긴 장을 보여 준다. 슬라이드와 그 장에 딸린 것만 바꾸고, 버튼은 같은 요소로 남긴다. state.index는 넘긴 뒤의 순서다. */
export function showPlayerPage(host, state, slide, direction) {
	const { count, first, last, preload } = page(state);
	replaceSlide(host.querySelector('.player__slide'), slide, direction);
	host.querySelector('.player__preload').replaceChildren(...preload.map((image) => toDom(image)));
	host.querySelector('.player__count').textContent = count;
	host.querySelector('[data-key="prev"]').disabled = first;
	host.querySelector('[data-key="next"]').disabled = last;
}

/**
 * 재생 화면(트리). state = { slides, images, theme, index, mode: 'single' | 'scroll', links }. images는 ID → 이미지(Map)이고 없어도 된다.
 * theme은 덱의 테마 이름이다. 모든 장을 그 테마로 그린다(없으면 기본 테마).
 * links가 true면 출처 표기가 누를 수 있는 링크다(공유 보기). 편집 화면의 재생은 글자만 그린다.
 * actions = { prev, next, toggleMode, tapStage, pressStage, releaseStage, exit? }. exit가 없으면 종료 버튼을 그리지 않는다(공유 보기).
 */
export function playerView({ slides, images = null, theme = null, index, mode, links = false }, actions) {
	const single = mode === 'single';
	const { count, first, last, preload } = page({ slides, images, index });
	return h('div', { class: 'player__frame', 'data-mode': mode }, [
		single
			// 한 장씩: 슬라이드 바깥을 포함해 화면 어디를 눌러도 다음 장으로 간다.
			? h('div', { class: 'player__stage', onclick: actions.tapStage, onpointerdown: actions.pressStage, onpointerup: actions.releaseStage }, [
				h('div', { class: 'player__slide' }, [slideTree(slides[index], { images, links, theme })]),
				h('div', { class: 'player__preload', hidden: true, 'aria-hidden': 'true' }, preload),
			])
			: h('div', { class: 'player__scroll' }, [
				h('ol', { class: 'player__list' }, slides.map((slide, position) => h('li', {
					class: Math.abs(position - index) > EAGER_PAGES ? 'player__page player__page--deferred' : 'player__page',
					'data-index': String(position),
					// 먼 장의 이미지는 그 장이 화면에 가까워질 때 받는다. 칸의 자리와 대표 색은 그 전에 잡혀 있다.
				}, [slideTree(slide, { images, links, theme, lazy: Math.abs(position - index) > EAGER_PAGES })]))),
			]),
		// 넘기기, 보기 전환, 종료를 모두 엄지가 닿는 아래에 둔다.
		h('nav', { class: 'player__bar' }, [
			single && button({ icon: 'prev', label: '이전', disabled: first, 'data-key': 'prev', onclick: actions.prev }),
			h('span', { class: 'player__count', 'aria-live': 'polite' }, [single ? count : `전체 ${slides.length}장`]),
			single && button({ icon: 'next', label: '다음', disabled: last, 'data-key': 'next', onclick: actions.next }),
			button({ icon: single ? 'scroll' : 'single', label: single ? '스크롤' : '한 장씩', 'data-key': 'mode', onclick: actions.toggleMode }),
			actions.exit && button({ icon: 'close', label: '종료', 'data-key': 'exit', onclick: actions.exit }),
		]),
	]);
}

/**
 * 재생 화면을 화면 전체에 띄운다.
 *
 * @param slides 순서대로 정렬된 슬라이드
 * @param images 이 덱의 이미지(ID → 이미지, image-fit.js imageMap)
 * @param theme 덱의 테마 이름
 * @param index 시작할 장
 * @param fullscreen 브라우저의 전체 화면을 요청할지. 사용자가 버튼을 누른 직후에만 허용된다
 * @param links 출처 표기를 누를 수 있는 링크로 그릴지(공유 보기)
 * @param onExit (보고 있던 장의 순서) => 종료 버튼을 눌렀을 때. 없으면 종료 버튼이 없다
 */
export function openPlayer({ slides, images = null, theme = null, index = 0, fullscreen = false, links = false, onExit = null }) {
	const state = { slides, images, theme, index, mode: 'single', links };
	const host = toDom(h('div', { class: 'player' }));
	const listeners = new AbortController();
	const press = { x: 0, y: 0, swiped: false };

	// 넘기기(slide-turn.js). 화면 전체를 다시 그리는 것은 보기를 바꿀 때뿐이다.
	const turner = slideTurner({
		draw: (next) => toDom(slideTree(state.slides[next], { images, links, theme })),
		show: (next, slide, direction) => {
			state.index = next;
			showPlayerPage(host, state, slide, direction);
		},
	});

	function render() {
		// 다시 그리면 누른 버튼도 새로 만들어진다. 키보드로 쓰는 사람이 자리를 잃지 않게 같은 버튼에 포커스를 돌려준다.
		const key = host.contains(document.activeElement) ? document.activeElement.dataset.key : null;
		mount(host, playerView(state, actions));
		if (key) {
			host.querySelector(`[data-key="${key}"]:not(:disabled)`)?.focus();
		}
	}

	function go(delta) {
		const from = turner.target(state.index);
		const next = stepIndex(from, delta, state.slides.length);
		if (state.mode === 'single' && next !== from) {
			turner.turn(next, delta);
		}
	}

	// 넘기는 중에 보기를 바꾸거나 종료하면, 가려던 장에 이미 온 것으로 본다.
	function settle() {
		state.index = turner.target(state.index);
		turner.cancel();
	}

	// 스크롤 보기에서 화면 가운데에 가장 가까운 장.
	function centerIndex() {
		const scroller = host.querySelector('.player__scroll');
		const box = scroller.getBoundingClientRect();
		const center = box.top + box.height / 2;
		let nearest = state.index;
		let distance = Infinity;
		for (const page of scroller.querySelectorAll('.player__page')) {
			const pageBox = page.getBoundingClientRect();
			const gap = Math.abs(pageBox.top + pageBox.height / 2 - center);
			if (gap < distance) {
				distance = gap;
				nearest = Number(page.dataset.index);
			}
		}
		return nearest;
	}

	function close() {
		listeners.abort();
		host.remove();
		if (fullscreen && document.fullscreenElement) {
			document.exitFullscreen().catch(() => {});
		}
	}

	const actions = {
		prev: () => go(-1),
		next: () => go(1),
		tapStage: (event) => {
			// 방금 스와이프로 넘겼으면 뒤따라오는 누르기는 무시한다.
			// 출처 표기의 링크를 누른 것이면 링크만 열고 장은 넘기지 않는다.
			if (!press.swiped && !event.target.closest('a')) {
				go(1);
			}
		},
		pressStage: (event) => {
			press.x = event.clientX;
			press.y = event.clientY;
			press.swiped = false;
		},
		releaseStage: (event) => {
			// 탭인지 넘기기인지는 편집 화면과 같은 기준으로 가린다(swipe.js). 왼쪽으로 밀면 다음 장이다.
			const direction = swipeDirection(event.clientX - press.x, event.clientY - press.y);
			if (direction !== 0) {
				press.swiped = true;
				go(direction);
			}
		},
		toggleMode: () => {
			settle();
			if (state.mode === 'single') {
				state.mode = 'scroll';
				render();
				// 보고 있던 장이 화면 가운데에 오게 한다.
				host.querySelector(`.player__page[data-index="${state.index}"]`).scrollIntoView({ block: 'center' });
			}
			else {
				state.index = centerIndex();
				state.mode = 'single';
				render();
			}
		},
		exit: onExit && (() => {
			settle();
			const index = state.mode === 'scroll' ? centerIndex() : state.index;
			close();
			onExit(index);
		}),
	};

	// 키보드(노트북·리모컨): → Space PageDown = 다음, ← PageUp = 이전, Esc = 종료.
	document.addEventListener('keydown', (event) => {
		const onButton = event.target instanceof Element && event.target.closest('button') !== null;
		if (event.key === 'Escape' && actions.exit) {
			actions.exit();
		}
		else if (state.mode !== 'single') {
			return; // 스크롤 보기에서는 방향키가 브라우저의 스크롤로 쓰인다
		}
		else if (event.key === 'ArrowRight' || event.key === 'PageDown' || (event.key === ' ' && !onButton)) {
			event.preventDefault();
			go(1);
		}
		else if (event.key === 'ArrowLeft' || event.key === 'PageUp') {
			event.preventDefault();
			go(-1);
		}
	}, { signal: listeners.signal });

	document.body.append(host);
	render();
	if (fullscreen) {
		// 전체 화면을 지원하지 않거나(iPhone의 Safari) 거부되어도 재생은 창 안에서 그대로 된다.
		document.documentElement.requestFullscreen?.()?.catch(() => {});
	}
}
