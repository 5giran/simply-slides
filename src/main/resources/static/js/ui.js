// 화면들이 함께 쓰는 작은 부품: 아이콘, 버튼, 알림, 대화상자, 복사, 길게 누르기, 입력 뒤 화면 배율 되돌리기.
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

/** 화면 위쪽(안전 영역 안)에 잠깐 보이는 알림. 대화상자가 떠 있어도 그 위에 보인다(popover는 최상위 층에 그려진다). */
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

// ── 링크 복사 ──
// 클립보드와 공유 창은 사용자가 누른 그 순간에만 허락된다(WebKit은 기다린 뒤에 부르면 거절할 수 있다).
// 그래서 copyLink는 누르기를 받은 함수에서 바로 부르고, 안에서도 첫 await보다 먼저 클립보드(없으면 공유 창)를 부른다.

// 클립보드 요청이 이 시간 안에 끝나지 않으면 못 한 것으로 보고 다음 방법으로 넘어간다(반응 없이 멈춰 있지 않게).
const COPY_TIMEOUT_MS = 2000;
// 누른 버튼의 글자를 "복사했어요"로 바꿔 두는 시간.
const COPIED_LABEL_MS = 2000;

/**
 * 글자를 클립보드에 복사한다. 클립보드 요청은 이 함수의 첫 await보다 먼저 나간다.
 *
 * @returns 'copied' | 'rejected'(브라우저가 거절함) | 'timeout'(시간 안에 답이 없음)
 */
export async function copyText(text) {
	let timer;
	const timeout = new Promise((resolve) => {
		timer = setTimeout(resolve, COPY_TIMEOUT_MS, 'timeout');
	});
	try {
		return await Promise.race([navigator.clipboard.writeText(text).then(() => 'copied'), timeout]);
	}
	catch {
		return 'rejected';
	}
	finally {
		clearTimeout(timer);
	}
}

/**
 * 링크 복사의 다음 걸음을 고른다. 어느 결과에도 눈에 보이는 반응이 하나는 있다.
 *
 * @param copied 복사 결과: 'copied' | 'unavailable'(클립보드가 없음) | 'rejected' | 'timeout'
 * @param share 공유 창: 'available'(열 수 있음) | 'unavailable' | 열어 본 뒤에는 'shared' | 'dismissed'(사용자가 닫음) | 'failed'
 * @returns 'notify'(복사했다고 알림) | 'share'(공유 창을 연다) | 'show-link'(링크를 직접 고르는 창) | 'done'(공유 창이 떴으니 끝)
 */
export function nextCopyStep(copied, share) {
	if (copied === 'copied') {
		return 'notify';
	}
	if (share === 'available') {
		return 'share';
	}
	return share === 'shared' || share === 'dismissed' ? 'done' : 'show-link';
}

// 공유 창을 지금 열 수 있는가. 클립보드를 기다리는 사이 사용자의 누르기가 지나갔으면 열어도 거절되므로 시도하지 않는다.
function canShare() {
	return typeof navigator.share === 'function' && navigator.userActivation?.isActive !== false;
}

// 기기의 공유 창을 연다(거기에 "복사"가 있다). 공유 요청도 첫 await보다 먼저 나간다.
async function shareLink(link) {
	try {
		await navigator.share({ url: link });
		return 'shared';
	}
	catch (error) {
		return error?.name === 'AbortError' ? 'dismissed' : 'failed';
	}
}

// 버튼 → 원래 글자와 되돌리는 타이머. 연달아 눌러도 원래 글자를 잃지 않는다.
const flashedLabels = new WeakMap();

// 누른 버튼의 글자를 잠깐 바꿨다가 되돌린다.
function flashLabel(pressed, text) {
	const label = pressed?.querySelector('.button__label');
	if (!label) {
		return;
	}
	const before = flashedLabels.get(pressed);
	clearTimeout(before?.timer);
	const original = before?.original ?? label.textContent;
	label.textContent = text;
	flashedLabels.set(pressed, {
		original,
		timer: setTimeout(() => {
			label.textContent = original;
			flashedLabels.delete(pressed);
		}, COPIED_LABEL_MS),
	});
}

/**
 * 링크를 복사하고 결과를 알린다. 누르기를 받은 함수에서 바로 부른다.
 * 복사하지 못하면 기기의 공유 창을 열고, 그것도 안 되면 링크를 직접 고를 수 있게 보여 준다(nextCopyStep).
 *
 * @param pressed 누른 버튼(선택). 주면 복사됐을 때 그 버튼의 글자도 잠깐 "복사했어요"가 된다.
 *   알림은 화면 위쪽에 뜨는데, 화면이 확대돼 있으면 보이는 곳 밖일 수 있다. 방금 누른 버튼은 보이는 곳에 있다
 */
export async function copyLink(link, label, pressed = null) {
	// 클립보드가 없으면(https가 아닌 곳, 일부 앱 안 브라우저) 기다리지 않고 바로 다음 걸음으로 간다.
	const copied = navigator.clipboard?.writeText ? await copyText(link) : 'unavailable';
	let step = nextCopyStep(copied, canShare() ? 'available' : 'unavailable');
	if (step === 'share') {
		step = nextCopyStep(copied, await shareLink(link));
	}
	if (step === 'notify') {
		flashLabel(pressed, '복사했어요');
		toast(`${label}를 복사했어요.`);
	}
	if (step !== 'show-link') {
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

/**
 * 판 바깥의 어두운 부분(backdrop)을 누른 것인가.
 * backdrop을 누르면 누른 대상이 dialog 자신이다. 판 안의 버튼이나 글자를 누르면 대상이 그 요소라서, 좌표가 어떻게 나오든 바깥이 아니다.
 * dialog 자신의 여백을 눌러도 대상은 dialog라서, 그 경우만 좌표로 가린다.
 *
 * @param targetIsDialog 누른 대상이 dialog 자신인가(안의 요소가 아니다)
 * @param point 누른 자리 { x, y }
 * @param box dialog의 자리 { left, right, top, bottom }
 */
export function isBackdropPress(targetIsDialog, point, box) {
	return targetIsDialog && (point.x < box.left || point.x > box.right || point.y < box.top || point.y > box.bottom);
}

// 바깥을 눌러 닫기는 closedby="any"가 해 준다. 이 속성을 모르는 브라우저(Safari)에서만 직접 처리한다.
// 누르기와 떼기가 모두 backdrop일 때만 닫는다(글자를 끌어 고르다 바깥에서 뗀 경우는 닫지 않는다).
// 닫는 것은 click에서 한다. 누른 것이 판 안의 버튼이면 그 버튼의 click이 그대로 일어난다.
function closeOnOutsidePress(dialog) {
	if ('closedBy' in HTMLDialogElement.prototype) {
		return;
	}
	const onBackdrop = (event) => isBackdropPress(event.target === dialog, { x: event.clientX, y: event.clientY }, dialog.getBoundingClientRect());
	let pressedBackdrop = false;
	dialog.addEventListener('pointerdown', (event) => {
		pressedBackdrop = onBackdrop(event);
	});
	dialog.addEventListener('click', (event) => {
		if (pressedBackdrop && onBackdrop(event)) {
			dialog.close();
		}
		pressedBackdrop = false;
	});
}

// ── 길게 누르기 ──

const LONG_PRESS_MS = 500;
const LONG_PRESS_MOVE_PX = 10;

/**
 * container 안에서 selector에 맞는 요소를 길게 누르면 handler(그 요소, press)를 부른다.
 * press는 { pointerId, x, y }(누른 손가락과 누른 자리)다. 마우스 오른쪽 버튼이면 이어서 그을 손가락이 없어서 pointerId가 null이다.
 * 전체보기의 썸네일(옮기기·삭제), 이미지 패널의 사진(삭제), 슬라이드의 글자(강조 고르기)가 함께 쓴다.
 * - 누른 채 0.5초가 지나면 길게 누른 것이다. 그 전에 손가락이 움직이거나(스크롤) 떼어지면 취소한다.
 * - 마우스에서는 오른쪽 버튼이 길게 누르기를 대신한다. 길게 누르면 브라우저가 띄우는 메뉴는 막는다.
 * - 길게 누른 손가락을 뗄 때 따라오는 click은 여기서 삼킨다. 그 요소를 "누르는" 동작이 함께 일어나지 않게 한다.
 * container는 화면을 다시 그려도 남아 있는 바깥 요소여야 한다(안쪽 요소는 그릴 때마다 새로 만들어진다).
 */
export function onLongPress(container, selector, handler) {
	let timer = null;
	let press = null; // 누른 손가락과 자리: { pointerId, x, y }
	let byMouse = false;
	let fired = false; // 이번 누르기에서 handler를 이미 불렀는가

	const cancel = () => {
		clearTimeout(timer);
		timer = null;
	};
	const pressable = (event) => {
		const element = event.target.closest(selector);
		return element && container.contains(element) && !element.disabled ? element : null;
	};
	const fire = (element, at) => {
		fired = true;
		handler(element, at);
	};

	container.addEventListener('pointerdown', (event) => {
		cancel();
		fired = false;
		const element = pressable(event);
		if (!element) {
			return;
		}
		press = { pointerId: event.pointerId, x: event.clientX, y: event.clientY };
		byMouse = event.pointerType === 'mouse';
		timer = setTimeout(() => {
			timer = null;
			fire(element, press);
		}, LONG_PRESS_MS);
	});
	container.addEventListener('pointermove', (event) => {
		if (timer && Math.hypot(event.clientX - press.x, event.clientY - press.y) > LONG_PRESS_MOVE_PX) {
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
		const pressing = timer !== null && !byMouse; // 손가락을 떼지 않은 채 브라우저의 메뉴가 타이머보다 먼저 왔다
		cancel();
		// 터치 기기는 타이머와 contextmenu가 둘 다 일어난다. 타이머가 먼저 불렀으면 또 부르지 않는다.
		if (!fired) {
			fire(element, pressing ? press : { pointerId: null, x: event.clientX, y: event.clientY });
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

// ── 슬라이드 위의 입력 칸: 화면이 커지지 않는 글자 크기 ──
// iPhone(WebKit)은 글자가 16px보다 작은 입력 칸에 포커스가 가면 화면을 키우고, 입력이 끝나도 되돌리지 않는다.
// 그래서 글자가 작은 칸의 입력 칸은 글자를 16px로 두고, 칸의 글자와 같은 크기로 보이게 줄여 그린다(slide.css .slot-input--small).

// 입력 칸에서 화면이 커지지 않는 가장 작은 글자 크기(px). slide.css의 .slot-input--small과 같은 값이다.
const INPUT_FONT_PX = 16;

/**
 * 글자 크기가 fontPx인 칸에 놓는 입력 칸을 얼마로 줄여 그릴지. 1이면 줄이지 않는다(글자가 16px 이상이거나 크기를 읽지 못했다).
 * 브라우저 종류를 보지 않는다. 화면을 키우지 않는 브라우저에서도 같은 모양으로 그린다.
 */
export function inputScale(fontPx) {
	return fontPx > 0 && fontPx < INPUT_FONT_PX ? fontPx / INPUT_FONT_PX : 1;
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

/** 글자 한 칸을 입력받는다. 취소하면 null. 빈 값으로는 확인할 수 없다(required). multiline이면 여러 줄을 받고 Enter는 줄바꿈이다. */
export async function inputDialog({ title, label, value = '', okLabel = '확인', okIcon = 'check', maxlength, multiline = false }) {
	let entered = null;
	const answer = await openDialog({
		title,
		body: [
			h('label', { class: 'field' }, [
				h('span', { class: 'field__label' }, [label]),
				multiline
					? h('textarea', { class: 'input input--multiline', name: 'text', rows: '3', value, required: true, maxlength, autofocus: true, enterkeyhint: 'enter' })
					: h('input', { class: 'input', name: 'text', type: 'text', value, required: true, maxlength, autocomplete: 'off', autofocus: true, enterkeyhint: 'done' }),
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
			entered = dialog.querySelector('[name="text"]').value.trim();
			return entered !== '';
		},
	});
	return answer === 'ok' ? entered : null;
}
