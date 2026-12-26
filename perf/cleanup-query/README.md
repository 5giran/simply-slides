# 예약 정리의 후보 조회와 삭제 문장 측정

오래된 덱과 쓰이지 않는 파일을 지우는 예약 작업이 DB에 보내는 문장을 재는 도구. 결과는 [성능 측정](../../docs/performance.md#오래된-덱과-쓰이지-않는-파일의-후보-조회-21)에 있다.

- 재는 것
  - 후보 조회의 실행 계획: 읽은 행 수, 정렬 여부, 걸린 시간(`EXPLAIN ANALYZE`). 덱의 마지막 사용 시각 인덱스는 있을 때와 없을 때(`IGNORE INDEX`)를 견준다.
  - 삭제 문장 하나가 잡는 잠금(`performance_schema.data_locks`)과 걸린 시간. 지운 뒤 되돌리므로(`ROLLBACK`) 데이터는 바뀌지 않는다.
- 방법: MySQL 8.4 컨테이너를 하나 띄우고, 마이그레이션을 버전 순서로 적용하고, 데이터를 넣고, 조회를 세 번 돌린다(첫 실행은 디스크에서 읽는 시간이 섞인다). 끝나면 컨테이너를 지운다. 앱은 띄우지 않고 호스트 포트를 열지 않는다.

```bash
perf/cleanup-query/run.sh        # 저장소 루트에서. Docker만 있으면 된다. 1분 안에 끝난다
```

## 데이터 ([seed.sql](seed.sql))

| 테이블 | 행 수 | 내용 |
|---|---|---|
| deck | 100,001 | 150개만 181일보다 오래 쓰이지 않았다. 나머지는 최근 170일 안에 고르게 쓰였다 |
| slide | 200,100 | 덱마다 표지 두 장. 한 덱만 100장 |
| image_file | 100,000 | 50개만 어느 덱도 쓰지 않는다 |
| deck_image | 300,150 | 파일 하나를 덱 셋이 쓴다. 한 덱만 300장 |

- 덱 하나(ID 100001)는 상한까지 채웠다: 슬라이드 100장, 덱 이미지 300장, PDF 작업 3건. 덱 하나를 지우는 비용의 가장 큰 경우다.

## 파일

- [queries.sql](queries.sql): 후보 조회. 앱이 보내는 문장과 같은 모양이다(`DeckRepository.findUnusedSince`, `ImageFileRepository.findUnused`, `DeckRepository.findExistingIds`).
- [locks.sql](locks.sql): 삭제 문장의 잠금과 인덱스 크기.

## 되풀이할 때 알아 둘 것

- 읽은 행 수와 잠금 수는 컴퓨터의 부하와 무관하다. 걸린 시간은 그때 돌고 있던 것에 따라 달라진다.
- 같은 컴퓨터에 MySQL 컨테이너가 많이 떠 있으면 새 컨테이너가 뜨지 못한다(로그에 `io_setup() failed with EAGAIN`. 커널의 비동기 I/O 한도 `fs.aio-max-nr`를 다 쓴 것이다). 그때는 `MYSQL_ARGS=--innodb-use-native-aio=0 perf/cleanup-query/run.sh`로 돌린다.
- 컨테이너 이름이 겹치면 `NAME=다른이름`을 준다.
