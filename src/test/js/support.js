// 테스트가 함께 쓰는 도우미. 그리기 함수가 돌려주는 트리({ tag, attrs, children })를 훑는다.

/** 트리의 모든 요소 노드를 깊이 우선으로 모은다(문자열 노드는 빼고). */
export function elements(node, found = []) {
	if (node === null || typeof node === 'string') {
		return found;
	}
	found.push(node);
	node.children.forEach((child) => elements(child, found));
	return found;
}

/** class 속성에 이 이름이 들어 있는 요소들. */
export function byClass(tree, className) {
	return elements(tree).filter((node) => (node.attrs.class ?? '').split(' ').includes(className));
}

/** 트리에 들어 있는 모든 글자(문자열 노드)를 순서대로. */
export function texts(node, found = []) {
	if (typeof node === 'string') {
		found.push(node);
	}
	else if (node !== null) {
		node.children.forEach((child) => texts(child, found));
	}
	return found;
}

/** 객체를 속까지 얼린다. 순수 함수가 입력을 바꾸면 테스트가 실패하게 한다. */
export function deepFreeze(value) {
	if (value !== null && typeof value === 'object') {
		Object.values(value).forEach(deepFreeze);
		Object.freeze(value);
	}
	return value;
}

/** DOM 없이 toDom을 시험하는 가짜 document. 무엇이 어떤 방법으로 들어갔는지만 기록한다. */
export function fakeDocument() {
	const element = (tag) => ({
		tag,
		attributes: {},
		listeners: {},
		properties: {},
		childNodes: [],
		style: {
			properties: {},
			setProperty(name, value) {
				this.properties[name] = value;
			},
		},
		setAttribute(name, value) {
			this.attributes[name] = value;
		},
		addEventListener(type, listener) {
			this.listeners[type] = listener;
		},
		append(...nodes) {
			this.childNodes.push(...nodes);
		},
		set value(v) {
			this.properties.value = v;
		},
	});
	return {
		createElement: (tag) => element(tag),
		createElementNS: (namespace, tag) => element(tag),
		createTextNode: (text) => ({ textNode: text }),
	};
}
