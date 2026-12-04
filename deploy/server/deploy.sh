#!/usr/bin/env bash
# 서버에서 앱을 새 이미지로 바꾼다. deploy 사용자로 실행한다.
#
#   deploy.sh          GHCR의 main 이미지가 지금 배포된 커밋과 다르면 그 커밋으로 바꾼다.
#                      systemd 타이머(simply-slides-deploy.timer)가 1분마다 부른다.
#   deploy.sh <SHA>    그 커밋으로 바꾸고 자동 배포를 멈춘다(되돌리기). 다시 켜기: rm /opt/simply-slides/state/hold
#
# 바꾸는 순서: 저장소를 그 커밋으로 맞춤(compose, nginx 설정) → 이미지 받기 → 컨테이너 교체 → 헬스체크 통과 대기.
# 헬스체크가 실패하면 직전 커밋으로 되돌리고 실패로 끝난다. 실패한 커밋은 자동으로 다시 시도하지 않는다
# (다시 시도: rm /opt/simply-slides/state/failed).
set -euo pipefail

ROOT=${DEPLOY_ROOT:-/opt/simply-slides}
REPO=$ROOT/repo
STATE=$ROOT/state
IMAGE=${APP_IMAGE:-ghcr.io/5giran/simply-slides}
# compose.prod.yaml이 인증서와 /version 파일 위치를 이 값으로 찾는다.
export DEPLOY_ROOT=$ROOT
# sudo -u deploy로 실행하면 지금 폴더(예: /home/ubuntu)를 deploy가 못 읽어 docker compose가 실패한다.
cd "$ROOT" || exit 1

log() { echo "[deploy] $*"; }

compose() {
	docker compose --project-directory "$REPO" --env-file "$ROOT/.env" \
		-f "$REPO/compose.yaml" -f "$REPO/deploy/compose.prod.yaml" "$@"
}

# 그 커밋의 설정과 이미지로 바꾸고, 모든 컨테이너가 healthy가 될 때까지 기다린다.
# if 안에서 불리면 set -e가 꺼지므로 단계마다 실패를 직접 돌려준다.
switch_to() {
	local sha=$1
	log "$sha 로 바꾼다"
	git -C "$REPO" fetch --quiet origin "$sha" || return 1
	git -C "$REPO" checkout --quiet --detach "$sha" || return 1
	export IMAGE_TAG=$sha
	compose pull --quiet app || return 1
	compose up -d --wait --wait-timeout 180 --remove-orphans || return 1
	# 바뀐 nginx 설정을 읽게 하고, 새 앱 컨테이너의 IP를 다시 찾게 한다. 설정이 틀리면 여기서 실패한다.
	compose exec -T nginx nginx -c /etc/nginx/simply-slides/nginx.conf -t -q || return 1
	compose exec -T nginx nginx -c /etc/nginx/simply-slides/nginx.conf -s reload || return 1
}

mkdir -p "$STATE/public"

# 타이머와 사람이 동시에 실행해도 하나만 돈다.
exec 9>"$STATE/deploy.lock"
if ! flock -n 9; then
	log "다른 배포가 진행 중이다"
	exit 0
fi

# 주석 줄은 보지 않는다(예시 파일의 안내 문구에도 CHANGE_ME가 들어 있다).
if grep -Eq '^[^#]*CHANGE_ME' "$ROOT/.env"; then
	log "$ROOT/.env에 채우지 않은 값(CHANGE_ME)이 있다"
	exit 1
fi

if [[ ! -e $ROOT/certs/origin.pem || ! -e $ROOT/certs/origin.key ]]; then
	log "$ROOT/certs에 Cloudflare 원본 인증서(origin.pem, origin.key)가 없다"
	exit 1
fi

current=$(cat "$STATE/current" 2>/dev/null || true)

if [[ $# -eq 0 ]]; then
	if [[ -e $STATE/hold ]]; then
		exit 0
	fi
	# 공개 패키지라 인증 없이 받는다. 바뀐 것이 없으면 매니페스트만 확인하고 끝난다.
	docker pull --quiet "$IMAGE:main" >/dev/null
	target=$(docker image inspect --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}' "$IMAGE:main")
	if [[ -z $target || $target == "$current" || $target == "$(cat "$STATE/failed" 2>/dev/null || true)" ]]; then
		exit 0
	fi
else
	target=$1
	touch "$STATE/hold"
	log "자동 배포를 멈췄다. 다시 켜려면: rm $STATE/hold"
fi

started=$(date +%s)
if switch_to "$target"; then
	echo "$target" >"$STATE/current"
	echo "$target" >"$STATE/public/version"
	rm -f "$STATE/failed"
	log "완료: $target ($(($(date +%s) - started))초)"
	# 배포마다 예전 앱 이미지가 남는다. 이 저장소의 이미지 중 컨테이너가 쓰지 않고 만든 지 7일이 지난 것은 지운다.
	# 라벨로 앱 이미지만 고른다(until은 받은 시각이 아니라 만든 시각이라, 백업 때만 쓰는 rclone도 지워진다).
	# 그보다 오래된 커밋으로 되돌릴 때는 GHCR에서 SHA 태그로 다시 받는다.
	docker image prune --all --force --filter "until=168h" \
		--filter "label=org.opencontainers.image.source=https://github.com/5giran/simply-slides" >/dev/null ||
		log "오래된 이미지 정리 실패(배포는 성공)"
	exit 0
fi

log "실패: $target"
echo "$target" >"$STATE/failed"
compose logs --tail 50 app || true
if [[ -n $current ]]; then
	log "이전 커밋 $current 로 되돌린다"
	if switch_to "$current"; then
		log "되돌림 완료"
	else
		log "되돌리기도 실패했다. 직접 확인한다"
	fi
fi
exit 1
