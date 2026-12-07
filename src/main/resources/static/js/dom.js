// 화면을 "값(트리) → DOM"으로 만드는 두 함수.
// 그리기 함수는 h()로 "무엇을 그릴지"만 값으로 돌려주고, 실제 DOM은 toDom() 한 곳에서만 만든다.
// 글자는 여기서 createTextNode로만 들어간다. 문자열을 HTML로 해석하는 API는 앱 어디에서도 쓰지 않는다(테스트가 확인한다).

const SVG_NAMESPACE = 'http://www.w3.org/2000/svg';
const SVG_TAGS = new Set(['svg', 'use']);

/**
 * 요소 하나를 값으로 적는다.
 * children에는 요소(h의 결과)나 문자열을 넣는다. null, undefined, false는 버린다(조건부로 그릴 때 편하다).
 */
export function h(tag, attrs = {}, children = []) {
	return { tag, attrs, children: children.filter((child) => child !== null && child !== undefined && child !== false) };
}

/**
 * 트리를 실제 DOM으로 바꾼다. doc은 테스트에서 가짜로 바꿔 끼운다.
 * - 문자열 → 텍스트 노드
 * - on으로 시작하는 속성 → 함수만 받아 이벤트로 건다(문자열이면 인라인 스크립트라서 거부)
 * - style 속성 → 거부(인라인 스타일을 막는 CSP에서도 그대로 동작하게 class만 쓴다)
 */
export function toDom(node, doc = document) {
	if (typeof node === 'string') {
		return doc.createTextNode(node);
	}
	const element = SVG_TAGS.has(node.tag) ? doc.createElementNS(SVG_NAMESPACE, node.tag) : doc.createElement(node.tag);
	for (const [name, value] of Object.entries(node.attrs)) {
		if (value === null || value === undefined || value === false) {
			continue;
		}
		if (name.startsWith('on')) {
			if (typeof value !== 'function') {
				throw new Error(`이벤트 속성 ${name}에는 함수만 넣을 수 있습니다.`);
			}
			element.addEventListener(name.slice(2), value);
		}
		else if (name === 'style') {
			throw new Error('style 속성은 쓰지 않습니다. class를 쓰세요.');
		}
		else if (name === 'value') {
			element.value = value;
		}
		else {
			element.setAttribute(name, value === true ? '' : String(value));
		}
	}
	element.append(...node.children.map((child) => toDom(child, doc)));
	return element;
}

/** container의 내용을 이 트리로 통째로 바꾼다. */
export function mount(container, tree) {
	container.replaceChildren(toDom(tree));
}
