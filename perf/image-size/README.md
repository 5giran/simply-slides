# 이미지 용량 측정

표본 40장으로 이미지의 용량, 화질, 화면이 받는 양을 재는 도구. [성능 측정 계획](../../docs/perf-plan.md) 1번(WebP 품질), 2번(원본 vs 최적화), 6번(스크롤 보기의 전송량)을 여기서 잰다. 결과는 [성능 측정](../../docs/performance.md)의 같은 번호에 있다.

| 도구 | 재는 것 | 계획 |
|---|---|---|
| `WebpQuality.java` | 품질별 WebP의 용량, 기준 이미지 대비 SSIM, 변환 시간 | 1번 |
| `measure.py` | 한 장씩 올렸을 때 원본 용량, 저장된 크기별 WebP 용량, 단계별 시간 | 2번 |
| `make_deck.py` + `scroll.mjs` | 휴대폰 크기의 브라우저가 고르는 크기와 받는 바이트, 재방문 때 다시 받는 바이트 | 2번, 6번 |
| `make_original_page.py` + `scroll.mjs` | 원본을 그대로 보여 줄 때 받는 바이트(견줄 기준) | 6번 |

## 표본

40장을 `perf/image-size/samples/`에 둔다. 이 폴더의 내용은 커밋되지 않는다.

```bash
python3 perf/image-size/fetch_samples.py   # 32장을 받는다(약 86MB). 몰아 받으면 Wikimedia가 10분쯤 막는다. 스크립트가 기다렸다가 이어 받는다
sh perf/image-size/make_screens.sh         # 8장을 만든다. Chrome이 있어야 한다
```

- 받아 오는 32장: [samples.tsv](samples.tsv)의 목록. Wikimedia Commons에 자유 라이선스로 공개된 파일이고, 주소와 SHA-1, 라이선스, 출처 쪽을 적어 두었다.
  - 01\~20: 휴대폰 원본 JPEG 20장(iPhone 13\~15, Galaxy S23, Pixel 7. 900만\~4,900만 화소). 인물 6, 풍경 5, 음식 4, 어두운 실내 3, 그 밖의 실내 2장.
  - 21\~32: 스크린샷·표·그래프 PNG 12장(스프레드시트, 꺾은선 그래프, Grafana, 코드 편집기, 지도, 위키백과 화면).
- 직접 만드는 8장(33\~40): [screens.html](screens.html)의 화면을 헤드리스 Chrome으로 찍은 PNG다. 받아 온 표본에 없는 것을 채운다: 한글의 작은 글자(표, 대화, 설정 목록, 보고서), 1px 색 선(꺾은선 그래프, 일정표), 어두운 바탕의 가는 선과 색 글자(대시보드, 코드).
  - 화면 이름, 폭 x 높이, 화면 배율은 [make_screens.sh](make_screens.sh)에 있다. 숫자는 고정된 씨앗의 난수라서 다시 만들어도 같은 그림이다.
  - 글자는 저장소의 Pretendard로 그린다. 맥의 Chrome 159에서 만들었다. 다른 컴퓨터에서는 글자를 그리는 방식이 달라 바이트가 조금 다를 수 있다.
- 도구는 확장자로 묶음을 나눈다: JPEG는 사진, PNG는 스크린샷·표·그래프다.
- 다른 표본으로 재려면 폴더의 파일을 바꾸거나 다른 폴더를 인자로 준다. JPEG와 PNG만 읽는다.

## 1번: WebP 품질별 용량과 SSIM

```bash
java -cp "$(./gradlew -q -I perf/image-size/classpath.init.gradle printRuntimeClasspath)" \
  perf/image-size/WebpQuality.java perf/image-size/samples --json /tmp/quality.json
```

- 표본마다 서버와 같은 순서(디코딩 → 회전 정보 반영 → 줄이기)로 가로 1080의 기준 이미지를 만들고, 품질 75·80·85·90의 WebP로 바꾼 뒤 다시 풀어서 기준 이미지와 SSIM을 잰다. 다른 값은 `--qualities 50,60,70`, `--widths 480,1080,1920`으로 준다.
- 변환은 앱과 같은 라이브러리(scrimage가 실행하는 cwebp)로 한다. 그래서 앱의 실행 클래스패스로 돌린다. `classpath.init.gradle`은 그 jar 목록을 출력하는 Gradle 작업을 더할 뿐이고 `build.gradle.kts`는 고치지 않는다.
- 도구가 만든 품질 80, 가로 1080 파일은 서버가 저장한 `1080.webp`와 바이트 수가 같아야 한다(`measure.py`의 표와 견준다). 다르면 도구와 서버의 변환이 어긋난 것이다.
- SSIM: Wang 외(2004)의 정의 그대로다. 창은 11x11 가우시안(σ 1.5), 상수는 K1 0.01·K2 0.03. 이미지를 더 줄이지 않고 R·G·B 채널마다 계산해 평균한다. 투명한 곳은 흰 바탕에 올려 견준다. 밝기(Y)만 잰 값도 함께 낸다.
  - 두 파일의 SSIM만 계산할 수도 있다: `... perf/image-size/WebpQuality.java --compare a.png b.png`. 다른 구현의 값과 맞춰 볼 때 쓴다.
- 변환 시간은 컨테이너가 아니라 이 명령을 돌린 컴퓨터에서 잰 값이다. 표본마다 3번 변환한 중앙값이다. 다시 풀기와 SSIM 계산에 든 시간도 함께 낸다(품질 탐색이 한 번 해 볼 때마다 더 드는 일이다).
- 줄여 읽은 가로가 재려는 크기보다 작은 표본은 그 크기를 건너뛴다. 서버는 이런 경우 늘려서 만든다(약 560만 픽셀을 넘는 팔레트·투명 PNG). 그래서 가로 1920은 서버(33장)보다 3장 적은 30장이 나온다.

### 이미지별 품질 탐색과 견주기 (#20)

품질 탐색은 설정(`app.image.quality-search.enabled`)으로 켠다. 측정할 때는 `compose.quality-search.yaml`을 덮어써서 켜고, 크기별로 고른 품질을 로그에 남긴다.

```bash
# 탐색이 고를 품질과 용량을 미리 본다: 품질 50~95를 세 크기에서 모두 잰다(오래 걸린다)
java -cp "$(./gradlew -q -I perf/image-size/classpath.init.gradle printRuntimeClasspath)" \
  perf/image-size/WebpQuality.java perf/image-size/samples \
  --qualities 50,55,60,65,70,75,80,85,90,95 --widths 480,1080,1920 --runs 1 --json /tmp/sweep.json

# 고정 품질(탐색 끔)과 탐색을 같은 조건에서 연달아 잰다
P="docker compose -p simply-slides-perf -f compose.yaml -f perf/image-load/compose.perf.yaml"
$P up -d --build --wait
python3 perf/image-size/measure.py perf/image-size/samples > /tmp/fixed.md
$P -f perf/image-size/compose.quality-search.yaml up -d --force-recreate --wait app
python3 perf/image-size/measure.py perf/image-size/samples > /tmp/search.md
$P logs --no-log-prefix app | grep "품질"      # 크기별로 고른 품질
```

- 큰 이미지 동시 처리(계획 3번의 부하)도 같은 방법으로 견준다: 앱을 탐색을 켠 채로 새로 띄우고 [perf/image-load](../image-load/README.md)의 `load.py`를 돌린다.

## 2번: 한 장씩 올렸을 때의 용량과 시간

```bash
cp .env.example .env
docker compose -p simply-slides-perf -f compose.yaml -f perf/image-load/compose.perf.yaml up -d --build --wait
python3 perf/image-size/measure.py perf/image-size/samples   # 파이썬 표준 라이브러리만 쓴다. 표를 Markdown으로 출력한다
```

- 재는 것
  - 원본 용량과 저장된 크기별 WebP(가로 480·1080·1920) 용량. WebP 용량은 공개 주소의 `Content-Length`로 읽는다.
  - 단계별 시간: 업로드 주소 발급(`POST /api/deck/images/uploads`) → 저장소로 PUT → 완료 알림(`POST .../complete`) → 처리(완료 알림의 응답을 받은 때부터 상태 조회가 READY를 줄 때까지).
- 방법: 한 장이 READY가 된 뒤에 다음 장을 올린다(동시에 올리지 않는다). 같은 사진으로 한 바퀴 예열한 뒤 3번 되풀이하고, 장마다 시간의 중앙값을 쓴다.
- 조건: 로컬 docker compose. 앱 컨테이너 메모리 1g, 힙 512m(`.env`), CPU 2개(`perf/image-load/compose.perf.yaml`). 저장소는 compose의 MinIO다. 네트워크가 같은 컴퓨터 안이므로 PUT 시간은 실제 휴대폰 회선의 시간이 아니다.
- 프로젝트 이름(`-p simply-slides-perf`)을 따로 줘서 평소 쓰는 로컬 데이터(volume)와 섞이지 않게 한다. 포트(8080, 9000)는 같으므로 평소 쓰는 compose는 내려 둔다. 포트를 바꿔 띄웠으면 `--base`로 알려 준다.
- `compose.perf.yaml`은 큰 이미지 측정의 것을 같이 쓴다. CPU를 2개로 묶고, 되풀이해도 IP별 업로드 주소 발급 한도(1분 60회)에 걸리지 않게 한도를 올린다.

### 브라우저가 줄여서 올리는 경우

화면은 올리기 전에 긴 변을 2048px로 줄인다(`image-upload.js`). 위 측정은 줄이지 않은 원본을 API로 바로 올린 값이다. 줄인 파일로 같은 측정을 하려면 macOS의 `sips`로 비슷하게 만든다(브라우저의 인코더와 같지는 않다).

```bash
mkdir -p /tmp/samples-2048
for f in perf/image-size/samples/*.jpg; do
  sips -Z 2048 -s format jpeg -s formatOptions 92 "$f" --out "/tmp/samples-2048/$(basename "$f")"
done
python3 perf/image-size/measure.py /tmp/samples-2048
```

### 되풀이할 때 알아 둘 것

- 서버는 내용 해시가 같은 파일을 다시 변환하지 않는다. 그래서 스크립트는 올릴 때마다 파일 끝에 임의의 16바이트를 붙여 해시만 바꾼다. JPEG와 PNG의 디코더는 끝 표시 뒤의 바이트를 읽지 않으므로 그림과 변환 결과는 같다(스크립트가 실행마다 WebP 용량이 같은지 확인한다). 표의 원본 용량은 붙이기 전의 값이다.
- 처리 시간은 상태를 0.02초마다 조회해서 잰다. 그만큼 길게 재질 수 있다.
- 처리 방식을 바꾼 뒤 다시 잴 때는 같은 표본, 같은 명령으로 잰다.

## 2번·6번: 휴대폰 크기의 브라우저가 받는 양

위의 compose가 떠 있는 상태에서 덱을 만들고 브라우저로 연다.

```bash
# 6번: 이미지 200장, 슬라이드 100장 덱
python3 perf/image-size/make_deck.py perf/image-size/samples --out /tmp/deck.json
node perf/image-size/scroll.mjs "$(python3 -c "import json; print(json.load(open('/tmp/deck.json'))['shareUrl'])")"

# 2번: 표본마다 한 장씩 넣은 덱(사진 꽉, 사진+글)
python3 perf/image-size/make_deck.py perf/image-size/samples --each FULL_PHOTO --out /tmp/deck-full.json
python3 perf/image-size/make_deck.py perf/image-size/samples --each PHOTO_TEXT --out /tmp/deck-half.json

# 6번의 견줄 기준: 원본을 그대로 보여 주는 쪽
python3 perf/image-size/make_original_page.py perf/image-size/samples /tmp/original-page
python3 -m http.server 8090 --bind 127.0.0.1 --directory /tmp/original-page &
node perf/image-size/scroll.mjs http://127.0.0.1:8090/ --visits 1
```

- `make_deck.py`: 표본 40장을 다섯 번씩 올려 이미지 200장을 만든다. 파일 끝에 `copy-N`을 붙여 내용 해시만 다르게 하므로, 화면이 보기에는 주소가 서로 다른 200장이다. 슬라이드는 앞표지와 뒷표지(배경 사진 한 장씩), 사진 꽉 50장, 사진+글 28장, 구성원 20장(6명씩)이고 본문의 순서는 고정된 씨앗으로 섞는다. 만든 덱의 토큰을 `--out` 파일에 적는다(커밋하지 않는다).
- `scroll.mjs`: 헤드리스 Chrome을 폭 390px, 높이 844px, 화면 배율 3으로 띄워 주소를 열고, 재생 화면이면 [스크롤]을 눌러 스크롤 보기로 바꾼 뒤, 0.2초마다 화면 높이의 0.8배씩 끝까지 내린다. 그다음 Chrome을 끄고 같은 프로필로 다시 켜서(디스크 캐시만 남는다) 한 번 더 한다.
  - 적는 것: 요청 수, 네트워크로 받은 바이트(응답 헤더 포함. 캐시에서 꺼낸 요청은 0), 이미지 요청 수와 바이트, `<img>`가 고른 주소(가로 크기), 재방문에서 네트워크로 다시 간 요청.
  - Node 22 이상과 Chrome만 있으면 된다. Chrome DevTools Protocol을 직접 쓰고 다른 의존성은 없다. Chrome이 여는 포트는 `--port`(기본 9222)로 바꾼다.
- 바이트와 요청 수는 다시 재도 같다. 되풀이해도 같은 값이 나오는지로 측정이 흔들리지 않았는지 확인한다.
- 로컬에는 전송 압축이 없다. 덱 JSON과 JS·CSS의 바이트는 압축하지 않은 크기다.
