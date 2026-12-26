// PDF 인쇄용 화면: /print#{renderToken}. 사람이 아니라 PDF를 만드는 크롬(Gotenberg)이 연다.
// 재생·공유 화면과 같은 그리기 모듈(slide-render.js)로 모든 슬라이드를 한 장에 한 쪽씩 그린다. 그래서 화면과 PDF가 같다.
// 렌더링 토큰은 주소의 # 뒤에서 읽어 Authorization 헤더로만 보낸다(편집 토큰과 같은 방식).
//
// 크롬은 window.printStatus가 정해질 때까지 기다렸다가 PDF를 만든다.
// - 'ready': 데이터, 글꼴, 이미지가 모두 준비됐다. 사진은 JPEG으로 바뀌어 들어가 있다(print-photos.js)
// - 'failed': 하나라도 준비되지 않았다. 이때는 예외를 밖으로 던져서, 빈 화면이 PDF로 저장되지 않고 렌더링이 실패로 끝나게 한다

import { getPrintDeck } from './api.js';
import { h, mount } from './dom.js';
import { imageMap } from './image-fit.js';
import { embedPhotos, holdPhotos } from './print-photos.js';
import { slideTree } from './slide-render.js';

/**
 * 인쇄 화면(트리): 슬라이드 한 장이 한 쪽. 덱의 테마로 그린다. 출처 표기는 PDF에서도 눌리는 링크로 그린다.
 * 사진 <img>에는 주소가 없다(data-photo에 떼어 둔다). 화면에 붙인 뒤 embedPhotos가 크기를 골라 JPEG으로 바꿔 넣는다.
 */
export function printView(deck) {
	const images = imageMap(deck.images);
	return holdPhotos(h('ol', { class: 'print' }, deck.slides.map((slide) => (
		h('li', { class: 'print__page' }, [slideTree(slide, { images, theme: deck.theme, links: true })])
	))));
}

async function draw(root) {
	const { data: deck } = await getPrintDeck(location.hash.slice(1));
	document.title = deck.title;
	mount(root, printView(deck));
	// 글꼴: 화면에 쓰인 굵기가 실제로 왔는지 확인한다. 오지 않았으면 다른 글꼴로 그려진 PDF가 되므로 실패로 본다.
	await document.fonts.load('1em Pretendard');
	await document.fonts.ready;
	if (!document.fonts.check('1em Pretendard')) {
		throw new Error('글꼴을 불러오지 못했습니다.');
	}
	// 사진: 하나라도 받지 못하거나 넣지 못하면 거절된다.
	const page = root.querySelector('.print__page');
	if (page !== null) {
		await embedPhotos(root, page.getBoundingClientRect().width);
	}
}

async function start() {
	try {
		await draw(document.getElementById('app'));
		window.printStatus = 'ready';
	}
	catch (error) {
		window.printStatus = 'failed';
		throw error;
	}
}

// Node 테스트에서 이 모듈을 읽을 때는 화면이 없다.
if (typeof document !== 'undefined') {
	start();
}
