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

test('편집 토큰을 콘솔에 찍는 코드가 없다', () => {
	for (const { name, code } of sources) {
		assert.equal(/console\.(log|debug|info)/.test(code), false, `${name}에 console 출력이 있다`);
	}
});
