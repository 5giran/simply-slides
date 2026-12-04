import assert from 'node:assert/strict';
import { test } from 'node:test';

import { h, toDom } from '../../main/resources/static/js/dom.js';
import { fakeDocument } from './support.js';

test('글자는 텍스트 노드로만 들어간다(HTML로 해석되는 경로가 없다)', () => {
	const attack = '<script>alert(1)</script>';

	const element = toDom(h('p', { class: 'text' }, [attack]), fakeDocument());

	assert.deepEqual(element.childNodes, [{ textNode: attack }]);
});

test('속성은 setAttribute로, 자식은 순서대로 붙는다', () => {
	const element = toDom(h('div', { class: 'a', 'data-field': 'title' }, [h('span', {}, ['x']), 'y']), fakeDocument());

	assert.deepEqual(element.attributes, { class: 'a', 'data-field': 'title' });
	assert.equal(element.childNodes[0].tag, 'span');
	assert.deepEqual(element.childNodes[1], { textNode: 'y' });
});

test('on으로 시작하는 속성은 함수일 때만 받아 이벤트로 건다', () => {
	const onClick = () => {};

	const element = toDom(h('button', { onclick: onClick }, []), fakeDocument());

	assert.equal(element.listeners.click, onClick);
	assert.deepEqual(element.attributes, {});
});

test('on으로 시작하는 문자열 속성(인라인 스크립트)은 거부한다', () => {
	assert.throws(() => toDom(h('button', { onclick: 'alert(1)' }, []), fakeDocument()));
});

test('style 속성은 거부한다(인라인 스타일을 막는 CSP에서 깨지지 않게 class만 쓴다)', () => {
	assert.throws(() => toDom(h('div', { style: 'color: red' }, []), fakeDocument()));
});

test('값이 false나 null인 속성은 붙이지 않고, true는 값 없는 속성이 된다', () => {
	const element = toDom(h('button', { disabled: true, hidden: false, title: null }, []), fakeDocument());

	assert.deepEqual(element.attributes, { disabled: '' });
});

test('입력 칸의 value는 속성이 아니라 프로퍼티로 넣는다', () => {
	const element = toDom(h('textarea', { value: '<b>굵게</b>' }, []), fakeDocument());

	assert.equal(element.properties.value, '<b>굵게</b>');
	assert.deepEqual(element.attributes, {});
});

test('null 자식은 건너뛴다', () => {
	const tree = h('div', {}, [null, 'a', false, undefined]);

	assert.deepEqual(tree.children, ['a']);
});
