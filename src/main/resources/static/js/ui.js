// 화면들이 함께 쓰는 작은 부품: 아이콘, 버튼, 알림, 대화상자, 복사, 길게 누르기.
// 모양은 css/app.css 한 곳에 있다(docs/spec.md "디자인 규칙": 버튼은 아이콘 + 글자, 빨강은 삭제에만).

import { h, toDom } from './dom.js';

/** 아이콘(트리). 이름은 /icons.svg의 symbol id. 글자와 항상 함께 쓰므로 읽기 프로그램에는 숨긴다. */
export function icon(name) {
	return h('svg', { class: 'icon', 'aria-hidden': 'true', focusable: 'false' }, [h('use', { href: `/icons.svg#${name}` })]);
}

/**
 * 버튼(트리): 아이콘 + 글자.
 * kind: 'primary'(노랑, 화면의 주된 행동) | 'danger'(빨강, 삭제만) | 없음
 * note: 글자 아래 작은 설명(예: 준비 중)
 */
export function button({ icon: iconName, label, kind, note, class: className, ...attrs }) {
	const classes = ['button', kind && `button--${kind}`, className].filter(Boolean).join(' ');
	return h('button', { type: 'button', class: classes, ...attrs }, [
		iconName && icon(iconName),
		h('span', { class: 'button__label' }, [label]),
		note && h('span', { class: 'button__note' }, [note]),
	]);
}

// ── 알림(토스트) ──

let toastTimer;

/** 화면 위쪽에 잠깐 보이는 알림. 대화상자가 떠 있어도 그 위에 보인다(popover는 최상위 층에 그려진다). */
export function toast(message) {
	const region = document.getElementById('toast');
	region.textContent = message;
	region.hidden = false;
	if (region.showPopover) {
		// 이미 떠 있으면 숨겼다 다시 띄워서 방금 열린 대화상자보다 위로 올린다.
		if (region.matches(':popover-open')) {
			region.hidePopover();
		}
		region.showPopover();
	}
	clearTimeout(toastTimer);
	toastTimer = setTimeout(() => {
		if (region.hidePopover && region.matches(':popover-open')) {
			region.hidePopover();
		}
		region.hidden = true;
	}, 4000);
}

/** 글자를 클립보드에 복사한다. 성공 여부를 돌려준다. */
export async function copyText(text) {
	try {
		await navigator.clipboard.writeText(text);
		return true;
	}
	catch {
		return false;
	}
}

/** 링크를 복사하고 결과를 알린다. 복사가 막힌 브라우저에서는 링크를 직접 고를 수 있게 보여 준다. */
export async function copyLink(link, label) {
	if (await copyText(link)) {
		toast(`${label}를 복사했어요.`);
		return;
	}
	await openDialog({
		title: `${label}`,
		body: [
			h('p', { class: 'dialog__text' }, ['복사하지 못했어요. 아래 링크를 길게 눌러 복사해 주세요.']),
			h('textarea', { class: 'input input--link', readonly: true, rows: '3', value: link, 'aria-label': label }),
		],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
}

// ── 대화상자 ──
// 브라우저의 <dialog>를 showModal()로 연다. 뒤 화면 막기, 포커스 가두기, Esc·뒤로 가기로 닫기는 브라우저가 해 준다.

let dialogCount = 0;

/**
 * 대화상자를 열고, 닫히면 누른 버튼의 value를 돌려준다(Esc나 바깥을 눌러 닫으면 '').
 *
 * @param title 제목
 * @param body 본문(트리 배열)
 * @param actions [{ label, value, icon, kind, autofocus }] 아래에 놓일 버튼
 * @param sheet true면 화면 아래에서 올라오는 판
 * @param lightDismiss 바깥을 눌러 닫을 수 있는가. 기본은 판(sheet)일 때만 true
 * @param onSubmit (value, dialog) => false를 돌려주면 닫지 않는다(입력 검사)
 */
export function openDialog({ title, body = [], actions = [], sheet = false, lightDismiss = sheet, onSubmit }) {
	const titleId = `dialog-title-${++dialogCount}`;
	const dialog = toDom(h('dialog', { class: sheet ? 'dialog dialog--sheet' : 'dialog', 'aria-labelledby': titleId, closedby: lightDismiss ? 'any' : null }, [
		h('form', { method: 'dialog', class: 'dialog__form' }, [
			h('h1', { class: 'dialog__title', id: titleId }, [title]),
			...body,
			actions.length > 0 && h('div', { class: 'dialog__actions' }, actions.map(actionButton)),
		]),
	]));

	return new Promise((resolve) => {
		dialog.addEventListener('submit', (event) => {
			const value = event.submitter?.value ?? '';
			if (onSubmit && onSubmit(value, dialog) === false) {
				event.preventDefault();
			}
		});
		dialog.addEventListener('close', () => {
			const value = dialog.returnValue;
			dialog.remove();
			resolve(value);
		});
		if (lightDismiss) {
			closeOnOutsidePress(dialog);
		}
		document.body.append(dialog);
		dialog.showModal();
	});
}

// 취소·닫기는 폼을 제출하지 않고 바로 닫는다. 제출 버튼은 나머지 하나뿐이라, 입력 칸에서 Enter를 치면 그 버튼이 눌린다.
function actionButton(action) {
	const dismiss = action.value === 'cancel' || action.value === 'close';
	return button({
		type: dismiss ? 'button' : 'submit',
		value: action.value,
		label: action.label,
		icon: action.icon,
		kind: action.kind,
		autofocus: action.autofocus,
		onclick: dismiss ? (event) => closeDialog(event, action.value) : null,
	});
}

/** 대화상자 안의 버튼에서: 이 대화상자를 value로 닫는다. */
export function closeDialog(event, value) {
	event.currentTarget.closest('dialog').close(value);
}

// 바깥을 눌러 닫기는 closedby="any"가 해 준다. 이 속성을 모르는 브라우저(Safari)에서만 직접 처리한다.
// 누르기와 떼기가 모두 바깥일 때만 닫는다(글자를 끌어 고르다 바깥에서 뗀 경우는 닫지 않는다).
function closeOnOutsidePress(dialog) {
	if ('closedBy' in HTMLDialogElement.prototype) {
		return;
	}
	const outside = (event) => {
		const box = dialog.getBoundingClientRect();
		return event.clientX < box.left || event.clientX > box.right || event.clientY < box.top || event.clientY > box.bottom;
	};
	let pressedOutside = false;
	dialog.addEventListener('pointerdown', (event) => {
		pressedOutside = outside(event);
	});
	dialog.addEventListener('pointerup', (event) => {
		if (pressedOutside && outside(event)) {
			dialog.close();
		}
	});
}

// ── 길게 누르기 ──

const LONG_PRESS_MS = 500;
const LONG_PRESS_MOVE_PX = 10;

/**
 * container 안에서 selector에 맞는 요소를 길게 누르면 handler(그 요소)를 부른다.
 * 전체보기의 썸네일(옮기기·삭제)과 이미지 패널의 사진(삭제)이 함께 쓴다.
 * - 누른 채 0.5초가 지나면 길게 누른 것이다. 그 전에 손가락이 움직이거나(스크롤) 떼어지면 취소한다.
 * - 마우스에서는 오른쪽 버튼이 길게 누르기를 대신한다. 길게 누르면 브라우저가 띄우는 메뉴는 막는다.
 * - 길게 누른 손가락을 뗄 때 따라오는 click은 여기서 삼킨다. 그 요소를 "누르는" 동작이 함께 일어나지 않게 한다.
 * container는 화면을 다시 그려도 남아 있는 바깥 요소여야 한다(안쪽 요소는 그릴 때마다 새로 만들어진다).
 */
export function onLongPress(container, selector, handler) {
	let timer = null;
	let startX = 0;
	let startY = 0;
	let fired = false; // 이번 누르기에서 handler를 이미 불렀는가

	const cancel = () => {
		clearTimeout(timer);
		timer = null;
	};
	const pressable = (event) => {
		const element = event.target.closest(selector);
		return element && container.contains(element) && !element.disabled ? element : null;
	};
	const fire = (element) => {
		fired = true;
		handler(element);
	};

	container.addEventListener('pointerdown', (event) => {
		cancel();
		fired = false;
		const element = pressable(event);
		if (!element) {
			return;
		}
		startX = event.clientX;
		startY = event.clientY;
		timer = setTimeout(() => {
			timer = null;
			fire(element);
		}, LONG_PRESS_MS);
	});
	container.addEventListener('pointermove', (event) => {
		if (timer && Math.hypot(event.clientX - startX, event.clientY - startY) > LONG_PRESS_MOVE_PX) {
			cancel();
		}
	});
	container.addEventListener('pointerup', cancel);
	container.addEventListener('pointercancel', cancel);

	container.addEventListener('contextmenu', (event) => {
		const element = pressable(event);
		if (!element) {
			return;
		}
		event.preventDefault();
		cancel();
		// 터치 기기는 타이머와 contextmenu가 둘 다 일어난다. 타이머가 먼저 불렀으면 또 부르지 않는다.
		if (!fired) {
			fire(element);
		}
	});

	// 다른 듣는 곳보다 먼저 보려고 내려가는 단계(capture)에서 듣는다.
	// 키보드로 누른 click(detail이 0)은 손가락을 뗀 것이 아니므로 삼키지 않는다.
	container.addEventListener('click', (event) => {
		const afterLongPress = fired && event.detail !== 0;
		fired = false;
		if (afterLongPress) {
			event.preventDefault();
			event.stopPropagation();
		}
	}, true);
}

/** 확인을 묻는다. danger면 확인 버튼이 빨강이고(삭제), 처음 포커스는 안전한 쪽(취소)에 둔다. */
export async function confirmDialog({ title, message, okLabel, okIcon = 'check', danger = false }) {
	const answer = await openDialog({
		title,
		body: message ? [h('p', { class: 'dialog__text' }, [message])] : [],
		actions: [
			{ label: '취소', value: 'cancel', icon: 'close', autofocus: danger },
			{ label: okLabel, value: 'ok', icon: okIcon, kind: danger ? 'danger' : 'primary', autofocus: !danger },
		],
	});
	return answer === 'ok';
}

/** 글자 한 칸을 입력받는다. 취소하면 null. 빈 값으로는 확인할 수 없다(required). */
export async function inputDialog({ title, label, value = '', okLabel = '확인', okIcon = 'check', maxlength }) {
	let entered = null;
	const answer = await openDialog({
		title,
		body: [
			h('label', { class: 'field' }, [
				h('span', { class: 'field__label' }, [label]),
				h('input', { class: 'input', name: 'text', type: 'text', value, required: true, maxlength, autocomplete: 'off', autofocus: true, enterkeyhint: 'done' }),
			]),
		],
		actions: [
			{ label: '취소', value: 'cancel', icon: 'close' },
			{ label: okLabel, value: 'ok', icon: okIcon, kind: 'primary' },
		],
		onSubmit: (submitted, dialog) => {
			if (submitted !== 'ok') {
				return true;
			}
			entered = dialog.querySelector('input[name="text"]').value.trim();
			return entered !== '';
		},
	});
	return answer === 'ok' ? entered : null;
}
