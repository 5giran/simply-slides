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
	catch (error) {
		diagnosis.copyError = error?.name ?? String(error);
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
	diagnosis.userActive = navigator.userActivation?.isActive ?? '모름';
	return typeof navigator.share === 'function' && navigator.userActivation?.isActive !== false;
}

// 기기의 공유 창을 연다(거기에 "복사"가 있다). 공유 요청도 첫 await보다 먼저 나간다.
async function shareLink(link) {
	try {
		await navigator.share({ url: link });
		diagnosis.share = 'shared';
		return 'shared';
	}
	catch (error) {
		diagnosis.share = error?.name === 'AbortError' ? 'dismissed' : 'failed';
		diagnosis.shareError = error?.name ?? String(error);
		return error?.name === 'AbortError' ? 'dismissed' : 'failed';
	}
}

// ── 진단 표시(임시, #76) ──
// iPhone에서 "편집 링크 복사"에 반응이 없던 원인을 가리려고 넣었다. 실기기에서 확인한 뒤 이 커밋을 되돌린다.
// 복사 결과, 공유 창, 화면 배율, 알림이 그려진 자리를 누른 버튼 바로 아래에 글자로 보여 준다. 링크(토큰)는 찍지 않는다.
const diagnosis = { copyError: null, userActive: null, share: null, shareError: null };

// 진단 문장들. 알림을 띄운 뒤에 불러야 알림의 자리를 잴 수 있다.
function copyDiagnosis(copied, step) {
	const round = Math.round;
	const view = window.visualViewport;
	const lines = [
		`진단(임시) 복사: ${copied}${diagnosis.copyError ? `(${diagnosis.copyError})` : ''} → ${step}`,
		`공유 창: ${typeof navigator.share === 'function' ? '있음' : '없음'}, 누르기 안: ${diagnosis.userActive}, 결과: ${diagnosis.share ?? '열지 않음'}${diagnosis.shareError ? `(${diagnosis.shareError})` : ''}`,
		`환경: 보안 연결 ${window.isSecureContext}, 클립보드 ${Boolean(navigator.clipboard?.writeText)}, 앱 모드 ${matchMedia('(display-mode: standalone)').matches || navigator.standalone === true}, closedby ${'closedBy' in HTMLDialogElement.prototype}, popover ${'showPopover' in HTMLElement.prototype}`,
	];
	if (!view) {
		return [...lines, '화면 배율: 알 수 없음(visualViewport 없음)'];
	}
	const seen = { top: view.offsetTop, bottom: view.offsetTop + view.height, left: view.offsetLeft, right: view.offsetLeft + view.width };
	lines.push(`화면 배율 ${view.scale.toFixed(2)}, 보이는 곳: 위 ${round(seen.top)}~${round(seen.bottom)}, 왼쪽 ${round(seen.left)}~${round(seen.right)}`);
	const region = document.getElementById('toast');
	if (step === 'notify' && region) {
		const box = region.getBoundingClientRect();
		const drawn = box.width > 0 && box.height > 0;
		const inside = drawn && box.bottom > seen.top && box.top < seen.bottom && box.right > seen.left && box.left < seen.right;
		lines.push(`알림: ${drawn ? `위 ${round(box.top)}~${round(box.bottom)}, 왼쪽 ${round(box.left)}~${round(box.right)}` : '그려지지 않음'} → 보이는 곳 ${inside ? '안' : '밖'}`);
	}
	return lines;
}

function diagnosisView(lines) {
	return h('p', { class: 'dialog__text', 'data-copy-diagnosis': true }, lines.flatMap((line, index) => (index === 0 ? [line] : [h('br'), line])));
}

// 누른 버튼 바로 아래에 진단 문장을 둔다(앞의 것은 지운다). 누른 버튼을 모르면 보여 주지 않는다.
function showCopyDiagnosis(pressed, lines) {
	if (!pressed?.parentElement) {
		return;
	}
	pressed.parentElement.querySelector('[data-copy-diagnosis]')?.remove();
	pressed.after(toDom(diagnosisView(lines)));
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
	Object.assign(diagnosis, { copyError: null, userActive: null, share: null, shareError: null });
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
	const diagnosed = copyDiagnosis(copied, step);
	showCopyDiagnosis(pressed, diagnosed);
	if (step !== 'show-link') {
		return;
	}
	await openDialog({
		title: `${label}`,
		body: [
			h('p', { class: 'dialog__text' }, ['복사하지 못했어요. 아래 링크를 길게 눌러 복사해 주세요.']),
			h('textarea', { class: 'input input--link', readonly: true, rows: '3', value: link, 'aria-label': label }),
			diagnosisView(diagnosed),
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

// ── 화면 배율: 입력하는 동안 커진 화면을 되돌리기 ──
// iPhone(WebKit)은 글자가 16px보다 작은 입력 칸에 포커스가 가면 화면을 키우고, 입력이 끝나도 되돌리지 않는다.
// 커지는 것은 그대로 둔다(작은 글자를 고칠 때 도움이 된다). 입력이 끝났을 때 고치기 전 배율로 되돌린다.

// 배율이 이 값 이상이면 커진 것으로 본다. 1이 원래 크기이고, 1에서 아주 조금 벗어난 값은 원래 크기로 친다.
const ZOOMED_SCALE = 1.01;
// 입력이 끝난 뒤 배율을 보기까지 기다리는 시간. 다른 칸을 눌러 옮겨 간 것이면 그 사이에 새 입력 칸이 생긴다.
const ZOOM_CHECK_DELAY_MS = 100;
// 되돌리려고 건 배율 상한을 푸는 시간. 그 뒤에는 손가락으로 벌리는 확대가 전처럼 된다.
const ZOOM_RESET_HOLD_MS = 300;

let zoomBeforeEditing = null; // 고치기 시작할 때의 배율. 고치는 중이 아니면 null
let zoomResetTimer = null;

/** 지금 화면 배율. 손가락으로 벌렸거나 브라우저가 입력 칸에 맞춰 키운 값이다(브라우저 메뉴의 확대·축소는 여기에 잡히지 않는다). */
function pageZoom() {
	return window.visualViewport?.scale ?? 1;
}

/**
 * 입력이 끝났을 때 화면 배율을 되돌려야 하는가: 고치기 전에는 원래 크기였고 지금은 커져 있다.
 * 고치기 전에 이미 손으로 키워 둔 화면은 건드리지 않는다(되돌릴 수 있는 배율은 원래 크기 하나뿐이다).
 */
export function shouldRestoreZoom(before, now) {
	return before < ZOOMED_SCALE && now >= ZOOMED_SCALE;
}

/**
 * 이 입력 칸을 고치는 동안 커진 화면을, 입력이 끝나면(blur) 고치기 전 배율로 되돌린다. 포커스를 주기 전에 부른다.
 * 커지지 않는 브라우저(PC, Android)에서는 배율이 그대로라 아무 일도 일어나지 않는다.
 *
 * @param stillEditing () => 포커스가 다른 입력 칸으로 옮겨 가 계속 고치는 중인가. 그러면 되돌리지 않고 그 칸이 끝날 때 다시 본다
 *   (칸을 옮길 때마다 화면이 줄었다 커지지 않게)
 */
export function restoreZoomAfterEditing(input, stillEditing) {
	if (zoomBeforeEditing === null) {
		zoomBeforeEditing = pageZoom();
	}
	input.addEventListener('blur', () => {
		setTimeout(() => {
			if (zoomBeforeEditing === null || stillEditing()) {
				return;
			}
			const before = zoomBeforeEditing;
			zoomBeforeEditing = null;
			if (shouldRestoreZoom(before, pageZoom())) {
				resetZoom();
			}
		}, ZOOM_CHECK_DELAY_MS);
	}, { once: true });
}

// 화면 배율을 원래 크기로 되돌린다. 배율을 직접 정하는 API는 없어서, viewport의 배율 상한(maximum-scale)을 잠깐 1로 건다.
// 브라우저는 viewport 설정이 바뀌면 배율을 다시 맞춘다. 곧 원래 설정으로 돌려놓으므로 손가락 확대를 막지 않는다.
function resetZoom() {
	const viewport = document.querySelector('meta[name="viewport"]');
	if (!viewport || zoomResetTimer !== null) {
		return;
	}
	const content = viewport.getAttribute('content');
	viewport.setAttribute('content', `${content}, maximum-scale=1`);
	zoomResetTimer = setTimeout(() => {
		viewport.setAttribute('content', content);
		zoomResetTimer = null;
	}, ZOOM_RESET_HOLD_MS);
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
