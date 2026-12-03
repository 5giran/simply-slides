#!/usr/bin/env bash
# MySQL을 덤프해 압축하고 R2 백업 버킷에 올린다. deploy 사용자로 실행한다.
# simply-slides-backup.timer가 매일 04:00(KST)에 부른다. 손으로 돌려도 된다.
set -euo pipefail
# shellcheck source=deploy/backup/common.sh
source "$(dirname "$0")/common.sh"
prepare

name=simply_slides-$(date -u +%Y%m%dT%H%M%SZ).sql.gz
started=$(date +%s)

# --single-transaction: InnoDB 스냅샷으로 읽어서 테이블을 잠그지 않는다. 덤프하는 동안에도 서비스가 쓰기를 받는다.
# 비밀번호는 컨테이너 안의 환경 변수로만 넘긴다(명령줄에 남지 않게).
compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot \
	--single-transaction --quick --routines --triggers --events \
	--set-gtid-purged=OFF --no-tablespaces --databases "$MYSQL_DATABASE"' |
	gzip -9 >"$WORK/$name"

# 덤프가 중간에 끊기지 않았는지 확인한다. mysqldump는 끝까지 쓰면 마지막 줄에 이 문구를 남긴다.
last_line=$(gzip -dc "$WORK/$name" | tail -n 1)
if [[ $last_line != *'Dump completed'* ]]; then
	log "덤프가 끝까지 쓰이지 않았다: $name"
	exit 1
fi

rclone copyto "/data/$name" "r2:$BUCKET/$PREFIX/$name"
log "완료: $BUCKET/$PREFIX/$name ($(du -h "$WORK/$name" | cut -f1), $(($(date +%s) - started))초)"
