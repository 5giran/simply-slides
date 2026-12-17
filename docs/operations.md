# 운영 서버

```
사용자 → Cloudflare(DNS·프록시·HTTPS) → Lightsail 방화벽(443은 Cloudflare 대역만) → Nginx(443) → 앱(8080)
                                                                              └ /actuator/health만 → 앱 관리 포트(8081)
GitHub Actions: build → image(GHCR, amd64·arm64) → deployed(/version 확인)
서버: 1분마다 GHCR의 main 이미지를 확인해 바뀌었으면 교체 · 매일 04:00 MySQL 덤프 → R2 백업 버킷
```

| 파일 | 하는 일 |
|---|---|
| [deploy/compose.prod.yaml](../deploy/compose.prod.yaml) | `compose.yaml` 위에 덮어쓰는 운영 설정. GHCR 이미지, 바깥 포트는 nginx 443 하나, 컨테이너별 메모리 상한 |
| [deploy/nginx/](../deploy/nginx) | TLS, Cloudflare 실제 IP 복원, 경로 규칙, 본문 상한. Cloudflare 대역은 `update-cloudflare-ips.sh`로 다시 받는다 |
| [deploy/server/setup.sh](../deploy/server/setup.sh) | 새 서버를 한 번 준비한다(여러 번 실행해도 같다) |
| [deploy/server/deploy.sh](../deploy/server/deploy.sh) | 새 이미지로 교체, 헬스체크 실패 시 직전 커밋으로 되돌림 |
| [deploy/backup/](../deploy/backup) | `backup.sh`(덤프 → R2), `restore.sh`(R2 → MySQL) |

## 서버 준비 (처음 한 번)

```bash
curl -fsSL https://raw.githubusercontent.com/5giran/simply-slides/main/deploy/server/setup.sh -o setup.sh
less setup.sh && sudo bash setup.sh
# 출력되는 "남은 일"을 한다: /opt/simply-slides/.env와 backup.env 채우기(권한 600), certs/에 Cloudflare 원본 인증서
sudo -u deploy /opt/simply-slides/repo/deploy/server/deploy.sh   # 첫 배포. 이후는 타이머가 한다
```

## 이미지 저장소(R2) 준비 (처음 한 번)
앱은 버킷을 만들지 않는다(운영에서 `STORAGE_CREATE_BUCKETS`는 꺼져 있다). 아래를 Cloudflare에서 만들고 값을 `/opt/simply-slides/.env`에 넣는다. 변수 이름과 설명은 [env.prod.example](../deploy/server/env.prod.example)에 있다.

| 만들 것 | 설정 |
|---|---|
| 비공개 버킷 | 공개 설정 없음. CORS: 서비스 주소(Origin)에서 `PUT`, 헤더 `Content-Type` 허용. 수명 주기 규칙: `uploads/` 접두어는 1일 뒤 삭제(올리다 만 파일 정리) |
| 공개 버킷 | 커스텀 도메인 연결. 이 주소가 `IMAGE_PUBLIC_BASE_URL`이다 |
| R2 API 토큰 | 위 두 버킷에만 객체 읽기·쓰기. 백업 토큰과 따로 만든다 |

- CORS가 필요한 이유: 브라우저가 서비스 주소에서 받은 화면으로 R2 주소에 직접 `PUT`한다. 주소가 달라서 R2가 허락해야 한다. 공개 버킷은 `<img>`로만 읽으므로 CORS가 필요 없다.
- 새 환경 변수가 `.env`에 없으면 compose가 시작 전에 멈춰서(`${변수:?}`) 배포가 실패한다. 실패한 커밋은 자동으로 다시 시도하지 않으므로, 값을 먼저 넣은 뒤에 이 변경을 배포한다.

## 배포와 되돌리기

```bash
journalctl -u simply-slides-deploy -n 50                        # 배포 기록
sudo -u deploy /opt/simply-slides/repo/deploy/server/deploy.sh <SHA>   # 그 커밋으로 되돌리고 자동 배포를 멈춤
sudo -u deploy rm /opt/simply-slides/state/hold                 # 자동 배포 다시 켜기
sudo -u deploy rm /opt/simply-slides/state/failed               # 실패해서 건너뛴 커밋을 다시 시도
```

## Lightsail 방화벽
- 443(TCP): Cloudflare 대역에만 연다. IPv4와 IPv6 규칙이 따로 있어서 둘 다 넣는다. 대역 목록은 [cloudflare-ips.conf](../deploy/nginx/cloudflare-ips.conf)와 같다.
- 22(TCP): 모든 IP에 연다. 로그인은 키로만 되고(비밀번호·root 로그인 끔), OpenSSH 보안 업데이트는 자동으로 받는다. 처음에는 관리자 IP에만 열었다가 바꿨다([작업 장소가 바뀌면 SSH가 막혔다](troubleshooting.md#작업-장소가-바뀌면-ssh가-막혔다)). 배포는 서버가 받아 가므로 SSH를 쓰지 않는다.
- 그 밖의 포트는 열지 않는다. compose도 nginx 443 말고는 호스트에 포트를 열지 않는다(Docker가 연 포트는 ufw를 우회하므로 포트를 열지 않는 것이 1차 방어, 호스트 밖 방화벽이 2차 방어).

## 백업과 복구
- 매일 04:00(KST) `backup.sh`가 `mysqldump --single-transaction`을 gzip으로 압축해 R2 백업 전용 버킷 `mysql/simply_slides-{UTC 시각}.sql.gz`에 올린다. 30일이 지난 파일은 버킷의 수명 주기 규칙이 지운다.
- 이미지·PDF는 처음부터 R2에 있어서 DB만 백업한다.

복구 순서(새 서버 기준)

1. 위 [서버 준비](#서버-준비-처음-한-번)에서 첫 배포 전까지 한다(`.env`, `backup.env`, 인증서).
2. `sudo -u deploy /opt/simply-slides/repo/deploy/backup/restore.sh latest` — R2에서 가장 최근 백업을 받아 MySQL을 띄우고 되살린다. 날짜를 고르려면 파일 이름을 준다.
3. `sudo -u deploy /opt/simply-slides/repo/deploy/server/deploy.sh` — 앱을 띄운다. 이미 배포된 서버에서 복구했다면 `restore.sh`가 같은 이미지로 앱을 다시 띄운다.
4. Cloudflare DNS의 A 레코드를 새 서버 IP로 바꾸고, 기존 덱을 편집 링크와 공유 링크로 열어 본다.

복구 연습 기록

| 날짜 | 어디서 | 데이터 | 걸린 시간 |
|---|---|---|---|
| 2026-12-03 | 로컬(맥, Docker Desktop). R2 대신 MinIO, 빈 volume에서 시작 | 임시 테이블 20만 행, 덤프 105MB(압축 6.5MB) | 내려받기 + MySQL 초기화 + 가져오기 9초. 체크섬 일치, 이모지 그대로 |
| (예정) | 실서버(Lightsail), R2 | 운영 데이터 | (채울 자리) |

- 도메인 테이블이 아직 없어서 임시 테이블로 쟀다. 반복 문자열이라 압축률이 실제보다 높다. 걸린 시간은 덤프 크기(105MB)에 더 좌우된다.
