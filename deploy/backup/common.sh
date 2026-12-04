# backup.sh, restore.sh가 함께 쓰는 값과 함수. 직접 실행하지 않는다.
# shellcheck shell=bash disable=SC2034

ROOT=${DEPLOY_ROOT:-/opt/simply-slides}
REPO=$ROOT/repo
BACKUP_ENV=$ROOT/backup.env
RCLONE_IMAGE=rclone/rclone:1.76.0
# R2 안의 경로: {버킷}/mysql/simply_slides-{UTC 시각}.sql.gz
PREFIX=mysql

log() { echo "[$(basename "$0" .sh)] $*"; }

compose() {
	docker compose --project-directory "$REPO" --env-file "$ROOT/.env" \
		-f "$REPO/compose.yaml" -f "$REPO/deploy/compose.prod.yaml" "$@"
}

# rclone을 컨테이너로 실행한다. 작업 폴더를 /data로 연결한다.
rclone() {
	# 설정 파일 없이 환경 변수(backup.env)만 쓴다(--config "").
	docker run --rm --env-file "$BACKUP_ENV" -v "$WORK:/data" "$RCLONE_IMAGE" --config "" "$@"
}

prepare() {
	# 주석 줄은 보지 않는다(예시 파일의 안내 문구에도 CHANGE_ME가 들어 있다).
	if grep -Eq '^[^#]*CHANGE_ME' "$BACKUP_ENV"; then
		log "$BACKUP_ENV에 채우지 않은 값(CHANGE_ME)이 있다"
		exit 1
	fi
	BUCKET=$(sed -n 's/^BACKUP_BUCKET=//p' "$BACKUP_ENV")
	# 배포 스크립트가 쓰는 값. 백업·복구는 지금 떠 있는 이미지를 그대로 쓴다.
	IMAGE_TAG=$(cat "$ROOT/state/current" 2>/dev/null || echo none)
	export DEPLOY_ROOT=$ROOT IMAGE_TAG
	# sudo -u deploy로 실행하면 지금 폴더(예: /home/ubuntu)를 deploy가 못 읽어 docker compose가 실패한다.
	cd "$ROOT" || exit 1
	mkdir -p "$ROOT/tmp"
	WORK=$(mktemp -d -p "$ROOT/tmp")
	trap 'rm -rf "$WORK"' EXIT
}
