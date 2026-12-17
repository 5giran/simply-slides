#!/usr/bin/env bash
# 백업으로 MySQL을 되살린다. deploy 사용자로 실행한다. 절차는 docs/operations.md "백업과 복구".
#   restore.sh latest                          R2에서 가장 최근 백업
#   restore.sh simply_slides-20261204T190000Z.sql.gz   R2의 그 백업
#   restore.sh ./simply_slides-....sql.gz       서버에 있는 파일
# 덤프의 테이블은 기존 테이블을 지우고 다시 만든다(DROP TABLE IF EXISTS). 복구하는 동안 앱은 멈추고, 끝나면 다시 띄운다.
set -euo pipefail
# shellcheck source=deploy/backup/common.sh
source "$(dirname "$0")/common.sh"

if [[ $# -ne 1 ]]; then
	sed -n '2,7p' "$0"
	exit 1
fi
prepare
started=$(date +%s)

# 복구 중에 배포 타이머가 앱을 다시 띄우지 않게 배포와 같은 잠금을 잡는다.
mkdir -p "$ROOT/state"
exec 9>"$ROOT/state/deploy.lock"
if ! flock -n 9; then
	log "배포가 진행 중이다. 잠시 뒤 다시 실행한다"
	exit 1
fi

if [[ -f $1 ]]; then
	cp "$1" "$WORK/"
	name=$(basename "$1")
else
	name=$1
	if [[ $name == latest ]]; then
		name=$(rclone lsf "r2:$BUCKET/$PREFIX/" | sort | tail -n 1)
	fi
	log "내려받는다: $BUCKET/$PREFIX/$name"
	rclone copyto "r2:$BUCKET/$PREFIX/$name" "/data/$name"
fi

# 복구하는 동안 앱이 쓰지 않게 멈추고, MySQL만 띄운다(빈 volume이면 여기서 초기화된다).
compose stop app >/dev/null 2>&1 || true
compose up -d --wait mysql

log "복구한다: $name"
gzip -dc "$WORK/$name" |
	compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot'

tables=$(compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -e \
	"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()" "$MYSQL_DATABASE"')
log "완료: 테이블 ${tables}개, $(($(date +%s) - started))초"

# 배포된 적이 있는 서버면 같은 이미지로 앱을 다시 띄운다. 새 서버면 deploy.sh가 첫 배포를 한다.
if [[ $IMAGE_TAG != none ]]; then
	compose up -d --wait
	log "앱을 다시 띄웠다: $IMAGE_TAG"
else
	log "첫 배포가 아직 없다. 다음으로 실행: $REPO/deploy/server/deploy.sh"
fi
