#!/bin/sh
# 예약 정리의 후보 조회와 삭제 문장을 잰다. MySQL 8.4 컨테이너를 하나 띄우고, 마이그레이션을 적용하고,
# 데이터를 넣고, 실행 계획과 잠금을 출력한 뒤 컨테이너를 지운다. 앱은 띄우지 않는다. 호스트 포트를 열지 않는다.
# 쓰는 법(저장소 루트에서): perf/cleanup-query/run.sh
set -eu

NAME="${NAME:-simply-slides-cleanup-query}"
PASSWORD=measure-only
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"

# 비밀번호는 환경 변수로 준다. 명령줄에 주면 mysql이 줄마다 경고를 섞어 출력한다.
sql() {
  docker exec -i -e "MYSQL_PWD=$PASSWORD" "$NAME" mysql -uroot --default-character-set=utf8mb4 "$@" simply_slides
}

# MYSQL_ARGS: mysqld에 더 줄 옵션. 같은 컴퓨터에 MySQL 컨테이너가 많이 떠 있어서 새 컨테이너가 뜨지 못하면
# (로그에 "io_setup() failed with EAGAIN") MYSQL_ARGS=--innodb-use-native-aio=0 으로 돌린다.
docker run -d --name "$NAME" -e "MYSQL_ROOT_PASSWORD=$PASSWORD" -e MYSQL_DATABASE=simply_slides mysql:8.4 ${MYSQL_ARGS:-} >/dev/null
trap 'docker rm -f "$NAME" >/dev/null' EXIT

# 127.0.0.1(TCP)로 확인한다. 초기화용 임시 서버는 소켓만 열어서, 진짜 서버가 뜬 뒤에야 통과한다.
tries=0
until docker exec -e "MYSQL_PWD=$PASSWORD" "$NAME" mysqladmin ping --host=127.0.0.1 -uroot --silent >/dev/null 2>&1; do
  tries=$((tries + 1))
  if [ "$tries" -gt 60 ]; then
    echo "MySQL이 뜨지 않았다. 로그:" >&2
    docker logs "$NAME" 2>&1 | tail -20 >&2
    exit 1
  fi
  sleep 2
done

# 마이그레이션을 버전 순서로 적용한다(글자 순서로 읽으면 V10이 V2보다 먼저 온다).
for file in $(ls "$ROOT"/src/main/resources/db/migration/V*.sql | sort -V); do
  sql < "$file"
done

echo "## 데이터"
sql -t < "$HERE/seed.sql"

# 첫 실행은 디스크에서 읽는 시간이 섞인다. 세 번 돌리고 마지막 것을 본다.
for run in 1 2 3; do
  echo "## 후보 조회 ${run}번째"
  sql < "$HERE/queries.sql"
done

echo "## 삭제 문장의 잠금"
sql -t < "$HERE/locks.sql"
