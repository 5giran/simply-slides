import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { test } from 'node:test';

// 규칙: 슬라이드 글자는 항상 텍스트로 다룬다(HTML로 해석하지 않는다).
// 문자열을 HTML로 해석하는 API를 화면 코드 어디에서도 쓰지 않는지 파일을 읽어 확인한다.
const JS_DIR = new URL('../../main/resources/static/js/', import.meta.url);
const sources = readdirSync(JS_DIR)
	.filter((name) => name.endsWith('.js'))
	.map((name) => ({ name, code: readFileSync(new URL(name, JS_DIR), 'utf8') }));

test('화면 코드는 문자열을 HTML로 해석하는 API를 쓰지 않는다', () => {
	const sinks = /\b(innerHTML|outerHTML|insertAdjacentHTML|document\.write|setHTMLUnsafe|createContextualFragment|DOMParser)\b/;

	for (const { name, code } of sources) {
		assert.equal(sinks.test(code), false, `${name}에 HTML로 해석하는 API가 있다`);
	}
});

test('DOM 요소와 텍스트 노드는 dom.js 한 곳에서만 만든다', () => {
	const creators = /\b(createElement|createElementNS|createTextNode)\b/;

	for (const { name, code } of sources.filter((source) => source.name !== 'dom.js')) {
		assert.equal(creators.test(code), false, `${name}이 DOM을 직접 만든다`);
	}
});

// 규칙: 인라인 스타일을 쓰지 않는다(CSP가 style 속성을 막아도 화면이 같아야 한다).
// 요소마다 다른 값은 dom.js의 cssVars 통로(허용 목록 + 값 검사)로만 넣는다.
test('요소의 style을 건드리는 곳은 dom.js의 CSS 변수 통로뿐이다', () => {
	// 예외 하나: 편집 중인 글자 칸의 높이를 내용에 맞추는 줄(edit.js fitHeight). 값은 브라우저가 잰 숫자(px)다.
	const allowed = /input\.style\.height = /g;
	const styles = /\.style\b|\bsetProperty\b|\bcssText\b|setAttribute\(\s*['"]style['"]/;

	for (const { name, code } of sources.filter((source) => source.name !== 'dom.js')) {
		assert.equal(styles.test(code.replace(allowed, '')), false, `${name}이 style을 직접 바꾼다`);
	}
	const dom = sources.find((source) => source.name === 'dom.js').code;
	assert.equal(dom.match(/\.style\b/g).length, 1, 'dom.js에서 style을 바꾸는 곳은 한 줄이다');
});

test('편집 토큰을 콘솔에 찍는 코드가 없다', () => {
	for (const { name, code } of sources) {
		assert.equal(/console\.(log|debug|info)/.test(code), false, `${name}에 console 출력이 있다`);
	}
});
