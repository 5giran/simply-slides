import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

import { DEFAULT_THEME, THEMES, pickedTheme, themeOf, themePickerBody } from '../../main/resources/static/js/deck-theme.js';
import { toDom } from '../../main/resources/static/js/dom.js';
import { imagePanelView } from '../../main/resources/static/js/image-panel.js';
import { playerView } from '../../main/resources/static/js/player.js';
import { printView } from '../../main/resources/static/js/print.js';
import { slideTree } from '../../main/resources/static/js/slide-render.js';
import { byClass, deepFreeze, elements, fakeDocument, texts } from './support.js';

// Issue #56 완료 조건 (docs/acceptance.md 1절 "테마").
// 테마의 색 값은 css/slide.css 한 곳에 있다. 아래 테스트는 그 파일을 읽어서 계산하므로, 값을 바꾸면 여기서 바로 다시 잰다.

const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');
const withoutComments = (source) => source.replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, '');
const SLIDE_CSS = withoutComments(read('../../main/resources/static/css/slide.css'));

/**
 * slide.css에서 테마별 색 값을 읽는다: 테마 이름 → { 변수 이름: 값 }.
 * 기본 테마는 `.slide { }` 블록이고, 다른 테마는 `.slide[data-theme="이름"] { }` 블록이다.
 */
function themesInCss() {
	const themes = new Map();
	for (const [, name = DEFAULT_THEME, block] of SLIDE_CSS.matchAll(/^\.slide(?:\[data-theme="([A-Z_]+)"\])?\s*\{([^}]*)\}/gm)) {
		const colors = [...block.matchAll(/(--slide-[a-z-]+):\s*([^;]+);/g)].map(([, variable, value]) => [variable, value.trim()]);
		themes.set(name, Object.fromEntries(colors));
	}
	return themes;
}

/** 서버가 받는 테마 이름(Theme enum의 상수). */
function themesInServer() {
	const source = withoutComments(read('../../main/java/com/simplyslides/deck/Theme.java'));
	return {
		names: source.match(/enum Theme \{([^;]*);/)[1].split(',').map((name) => name.trim()).filter(Boolean),
		defaultName: source.match(/DEFAULT = (\w+);/)[1],
	};
}

// WCAG 2.2의 명암 대비: 두 색의 상대 휘도 L로 (L밝은 + 0.05) / (L어두운 + 0.05). 1(같은 색)부터 21(검정과 흰색)까지다.
function luminance(hex) {
	assert.match(hex, /^#[0-9a-f]{6}$/, `#rrggbb 색이 아님: ${hex}`);
	const [r, g, b] = [1, 3, 5].map((start) => {
		const channel = parseInt(hex.slice(start, start + 2), 16) / 255;
		return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
	});
	return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(a, b) {
	const [dark, light] = [luminance(a), luminance(b)].sort((x, y) => x - y);
	return (light + 0.05) / (dark + 0.05);
}

// Issue #98 완료 조건 (docs/acceptance.md "표지의 배경 사진").
const MIN_MARK_CONTRAST = 3; // 글자가 아닌 것(형광펜의 모양)이 바탕과 구분되는 기준(WCAG 2.2 AA 1.4.11)

test('새하얀 사진 위에서도 표지의 형광펜이 바탕과 구분된다', () => {
	const [, alpha] = SLIDE_CSS.match(/\.cover__image\.image-slot--filled::after\s*\{[^}]*background:\s*rgb\(0 0 0 \/ ([\d.]+)\)/);
	const gray = Math.round(255 * (1 - Number(alpha))).toString(16).padStart(2, '0');
	for (const [name, colors] of themesInCss()) {
		const ratio = contrast(colors['--slide-mark'], `#${gray.repeat(3)}`);
		assert.ok(ratio >= MIN_MARK_CONTRAST, `${name}: ${ratio.toFixed(2)}:1`);
	}
});

test('사진이 있는 표지의 부제와 연락처에는 슬라이드 바탕색 띠가 있다', () => {
	const [, band] = SLIDE_CSS.match(/\.cover__image ~ \.cover__sub\s*\{([^}]*)\}/);
	assert.match(band, /background:\s*var\(--slide-bg\)/);
});

// 테마 하나가 정해야 하는 값 전부. 강조색은 형광펜(--slide-mark) 하나다. 여기에 없는 이름을 더하면 테스트가 알린다.
const THEME_VARIABLES = ['--slide-bg', '--slide-ink', '--slide-sub', '--slide-ghost', '--slide-dim', '--slide-blank', '--slide-mark', '--slide-on-mark', '--slide-edge'];

// 글자색과 그 글자가 놓이는 바탕. 흐린 글자(--slide-ghost)는 기준에 넣지 않는다(docs/spec.md 디자인 규칙).
const TEXT_ON_BACKGROUND = [
	['글자와 슬라이드 바탕', '--slide-ink', '--slide-bg'],
	['보조 글자와 슬라이드 바탕', '--slide-sub', '--slide-bg'],
	['강조를 고르는 동안 강조하지 않은 글자와 슬라이드 바탕', '--slide-dim', '--slide-bg'],
	['형광펜 위의 글자와 형광펜', '--slide-on-mark', '--slide-mark'],
	['안내 글자와 빈 사진 칸', '--slide-sub', '--slide-blank'],
];

const MIN_CONTRAST = 4.5;

test('명암 대비 계산: 검정과 흰색은 21:1이고 같은 색은 1:1이다', () => {
	assert.equal(Math.round(contrast('#000000', '#ffffff') * 100) / 100, 21);
	assert.equal(contrast('#ffe600', '#ffe600'), 1);
	// 알려진 값: #777777은 흰 바탕에서 4.48:1로 기준 바로 아래다
	assert.equal(Math.round(contrast('#777777', '#ffffff') * 100) / 100, 4.48);
});

test('모든 테마에서 글자와 바탕의 명암 대비가 4.5:1 이상이다', () => {
	const themes = themesInCss();
	assert.ok(themes.size >= 2, '테마가 둘 이상 있다');

	for (const [name, colors] of themes) {
		for (const [label, text, background] of TEXT_ON_BACKGROUND) {
			const ratio = contrast(colors[text], colors[background]);
			assert.ok(ratio >= MIN_CONTRAST, `${name} ${label}: ${colors[text]} / ${colors[background]} = ${ratio.toFixed(2)}:1`);
		}
	}
});

test('형광펜을 그리는 규칙이 잰 쌍 그대로다: 바탕은 형광펜 색, 글자는 형광펜 위의 글자색', () => {
	const mark = SLIDE_CSS.match(/^\.slide \.mark\s*\{([^}]*)\}/m)[1];

	assert.match(mark, /background-color:\s*var\(--slide-mark\)/);
	assert.match(mark, /[^-]color:\s*var\(--slide-on-mark\)/);
});

test('모든 테마가 같은 이름의 색 값을 빠짐없이 정한다', () => {
	for (const [name, colors] of themesInCss()) {
		assert.deepEqual(Object.keys(colors).sort(), [...THEME_VARIABLES].sort(), name);
	}
});

test('강조색은 형광펜 하나이고 모든 테마에서 같은 값이다. 그라데이션은 없다', () => {
	const themes = themesInCss();
	const mark = themes.get(DEFAULT_THEME)['--slide-mark'];

	for (const [name, colors] of themes) {
		assert.equal(colors['--slide-mark'], mark, name);
		assert.equal(colors['--slide-on-mark'], themes.get(DEFAULT_THEME)['--slide-on-mark'], name);
	}
	assert.doesNotMatch(SLIDE_CSS, /gradient/);
});

// 기존 덱은 마이그레이션 뒤에도 그대로 보여야 한다. 기본 테마의 값은 테마가 하나뿐이던 때의 값이다.
test('기본 테마의 색은 테마가 하나뿐이던 때와 같다', () => {
	const light = themesInCss().get('LIGHT');

	assert.deepEqual(
		{ bg: light['--slide-bg'], ink: light['--slide-ink'], sub: light['--slide-sub'], ghost: light['--slide-ghost'], blank: light['--slide-blank'], mark: light['--slide-mark'] },
		{ bg: '#ffffff', ink: '#111111', sub: '#555555', ghost: '#9a9a9a', blank: '#e6e6e6', mark: '#ffe600' },
	);
	// 새로 생긴 두 값도 전과 같은 모습을 낸다: 형광펜 위의 글자는 글자색 그대로이고, 두르는 선은 보이지 않는다.
	assert.equal(light['--slide-on-mark'], light['--slide-ink']);
	assert.equal(light['--slide-edge'], 'transparent');
});

test('서버가 받는 테마 목록, 화면이 고르게 하는 목록, 스타일 파일에 색을 정해 둔 테마가 같다', () => {
	const server = themesInServer();
	const screen = THEMES.map((theme) => theme.id);
	const css = [...themesInCss().keys()];

	assert.deepEqual([...screen].sort(), [...server.names].sort());
	assert.deepEqual([...css].sort(), [...server.names].sort());
	// 기본 테마도 같다. 스타일 파일에서는 data-theme이 없는 `.slide` 블록이 기본 테마다.
	assert.equal(server.defaultName, DEFAULT_THEME);
	assert.doesNotMatch(SLIDE_CSS, new RegExp(`data-theme="${DEFAULT_THEME}"`));
	// 고르기 창에 보이는 이름은 모두 있고 서로 다르다.
	assert.equal(new Set(THEMES.map((theme) => theme.name)).size, THEMES.length);
	THEMES.forEach((theme) => assert.ok(theme.name.trim().length > 0, theme.id));
});

// ── 그리기: 네 화면이 같은 테마로 그린다 ──

const slides = deepFreeze([
	{ id: 1, position: 0, layout: 'FRONT_COVER', content: { title: '3분기 성과', subtitle: '홍길동', image: { imageId: 7 } } },
	{ id: 3, position: 1, layout: 'STATEMENT', content: { text: '한 장에 하나의 강조' } },
	{ id: 4, position: 2, layout: 'AGENDA', content: { items: ['지난 분기', '이번 분기'] } },
	{ id: 2, position: 3, layout: 'BACK_COVER', content: { message: '감사합니다' } },
]);

const themesOfSlides = (tree) => byClass(tree, 'slide').map((slide) => slide.attrs['data-theme']);

test('그리기 모듈은 받은 테마를 슬라이드 틀에 표시한다', () => {
	for (const theme of THEMES) {
		const tree = slideTree(slides[1], { theme: theme.id });

		assert.equal(tree.attrs['data-theme'], theme.id);
		assert.equal(toDom(tree, fakeDocument()).attributes['data-theme'], theme.id);
	}
});

test('테마를 받지 않으면 표시가 없고 기본 테마로 보인다', () => {
	for (const options of [undefined, {}, { theme: undefined }, { theme: null }]) {
		const element = toDom(slideTree(slides[1], options), fakeDocument());

		// data-theme이 없는 슬라이드에는 slide.css의 `.slide` 블록(기본 테마)만 걸린다.
		assert.equal(Object.hasOwn(element.attributes, 'data-theme'), false);
		assert.equal(element.attributes['data-layout'], 'STATEMENT');
	}
});

test('테마는 틀의 표시 하나만 바꾼다. 슬라이드 안의 구조와 글자는 같다', () => {
	for (const slide of slides) {
		const light = slideTree(slide, { theme: 'LIGHT' });
		const dark = slideTree(slide, { theme: 'DARK' });

		assert.deepEqual(dark.children, light.children);
		assert.deepEqual({ ...dark.attrs, 'data-theme': 'LIGHT' }, light.attrs);
	}
});

test('재생 화면은 받은 덱의 테마로 모든 장을 그린다(한 장씩, 스크롤)', () => {
	const actions = { prev() {}, next() {}, toggleMode() {}, tapStage() {}, pressStage() {}, releaseStage() {} };

	const single = playerView({ slides, theme: 'DARK', index: 1, mode: 'single' }, actions);
	assert.deepEqual(themesOfSlides(single), ['DARK']);

	const scroll = playerView({ slides, theme: 'DARK', index: 0, mode: 'scroll' }, actions);
	assert.deepEqual(themesOfSlides(scroll), slides.map(() => 'DARK'));

	// 테마가 없는 덱(테마가 생기기 전에 받아 둔 응답)은 표시 없이 그린다.
	const before = playerView({ slides, index: 0, mode: 'scroll' }, actions);
	assert.deepEqual(themesOfSlides(before), slides.map(() => null));
});

// 편집 화면 안에서 슬라이드를 그리는 곳은 한 군데가 더 있다: 이미지 패널의 "지금 칸의 사진" 미리보기.
test('이미지 패널의 미리보기도 받은 테마로 그린다', () => {
	const slide = { id: 9, position: 1, layout: 'FULL_PHOTO', content: { image: { imageId: 7 } } };
	const images = [{ id: 7, status: 'READY', width: 1600, height: 900, variants: [{ width: 480, url: 'https://img.example.com/7/480.webp' }] }];
	const panel = (theme) => imagePanelView({ slide, field: 'image', images, uploads: [], failures: new Set(), theme }, {});

	assert.deepEqual(themesOfSlides(byClass(panel('DARK'), 'image-panel__preview')[0]), ['DARK']);
	assert.deepEqual(themesOfSlides(byClass(panel(undefined), 'image-panel__preview')[0]), [null]);
});

test('인쇄 화면은 받은 덱의 테마로 모든 장을 그린다', () => {
	assert.deepEqual(themesOfSlides(printView({ title: '분기 보고', theme: 'DARK', slides, images: [] })), slides.map(() => 'DARK'));
	assert.deepEqual(themesOfSlides(printView({ title: '분기 보고', theme: 'LIGHT', slides, images: [] })), slides.map(() => 'LIGHT'));
});

// ── 고르기 창 ──

const deck = deepFreeze({ title: '분기 보고', theme: 'DARK', slides });

// 창의 본문은 트리 여러 개다. 한 뿌리 아래에 모아서 훑는다.
const pickerBody = (target = deck, onPick = () => {}) => ({ tag: 'form', attrs: {}, children: themePickerBody(target, onPick) });

test('고르기 창에는 테마마다 미리보기와 이름이 있고 지금 테마가 표시된다', () => {
	const choices = byClass(pickerBody(), 'theme-choice');

	assert.equal(choices.length, THEMES.length);
	choices.forEach((choice, i) => {
		assert.equal(choice.tag, 'button');
		assert.equal(choice.attrs.type, 'button');
		// 이름은 버튼의 글자다(미리보기는 aria-hidden이라 읽히지 않는다).
		assert.deepEqual(texts(byClass(choice, 'layout-choice__name')[0]), [THEMES[i].name]);
		assert.equal(byClass(choice, 'layout-choice__preview')[0].attrs['aria-hidden'], 'true');
		assert.equal(choice.attrs['aria-pressed'], String(THEMES[i].id === 'DARK'));
		// 창이 열릴 때의 포커스도 지금 테마에 간다(표시가 두 군데에 보이지 않게).
		assert.equal(choice.attrs.autofocus, THEMES[i].id === 'DARK');
	});
	assert.deepEqual(texts(byClass(pickerBody(), 'dialog__text')[0]), ['모든 장에 함께 적용돼요.']);
});

test('미리보기는 이 덱의 앞표지 글자를 그 테마로 그린다. 사진은 넣지 않는다', () => {
	const previews = byClass(pickerBody(), 'slide');

	assert.deepEqual(previews.map((slide) => slide.attrs['data-theme']), THEMES.map((theme) => theme.id));
	previews.forEach((preview) => {
		assert.equal(preview.attrs['data-layout'], 'FRONT_COVER');
		assert.deepEqual(texts(preview), ['3분기 성과', '홍길동']);
		// 사진이 덮으면 바탕색이 보이지 않는다. 이미지 칸도, 편집용 표시도 없다.
		assert.equal(byClass(preview, 'image-slot').length, 0);
		assert.equal(elements(preview).filter((node) => node.tag === 'img' || 'data-field' in node.attrs).length, 0);
	});
});

test('테마를 누르면 그 테마의 이름을 알린다', () => {
	const picked = [];
	const choices = byClass(pickerBody(deck, (event, theme) => picked.push([event, theme])), 'theme-choice');

	choices.forEach((choice) => choice.attrs.onclick('누른 이벤트'));

	assert.deepEqual(picked, THEMES.map((theme) => ['누른 이벤트', theme.id]));
});

test('테마가 없는 덱은 기본 테마로 본다', () => {
	assert.equal(themeOf({ slides }), DEFAULT_THEME);
	assert.equal(themeOf({ theme: 'DARK', slides }), 'DARK');
	const pressed = byClass(pickerBody({ slides }), 'theme-choice').map((choice) => choice.attrs['aria-pressed']);
	assert.deepEqual(pressed, THEMES.map((theme) => String(theme.id === DEFAULT_THEME)));
});

test('지금 테마를 다시 고르면 바꿀 것이 없다고 본다. 창을 그냥 닫아도 같다', () => {
	assert.equal(pickedTheme('LIGHT', deck), 'LIGHT');
	assert.equal(pickedTheme('DARK', deck), null);
	// 닫기 버튼, 바깥을 눌러 닫기, 목록에 없는 값
	for (const answer of ['close', '', undefined, 'PURPLE']) {
		assert.equal(pickedTheme(answer, deck), null, String(answer));
	}
});
