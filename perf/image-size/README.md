# 휴대폰 사진 업로드: 용량과 시간 측정

휴대폰 사진 10장을 한 장씩 올려서 장마다 원본 용량, 저장된 용량, 업로드에 걸린 시간을 재는 도구. 결과는 [성능 측정](../../docs/performance.md#휴대폰-사진-10장의-업로드-용량과-시간)에 있다.

- 재는 것
  - 원본 용량과 저장된 크기별 WebP(가로 480·1080·1920) 용량. WebP 용량은 공개 주소의 `Content-Length`로 읽는다.
  - 단계별 시간: 업로드 주소 발급(`POST /api/deck/images/uploads`) → 저장소로 PUT → 완료 알림(`POST .../complete`) → 처리(완료 알림의 응답을 받은 때부터 상태 조회가 READY를 줄 때까지).
- 방법: 한 장이 READY가 된 뒤에 다음 장을 올린다(동시에 올리지 않는다). 같은 사진으로 한 바퀴 예열한 뒤 3번 되풀이하고, 장마다 시간의 중앙값을 쓴다.
- 조건: 로컬 docker compose. 앱 컨테이너 메모리 1g, 힙 512m(`.env`), CPU 2개(`perf/image-load/compose.perf.yaml`). 저장소는 compose의 MinIO다. 네트워크가 같은 컴퓨터 안이므로 PUT 시간은 실제 휴대폰 회선의 시간이 아니다.

```bash
cp .env.example .env
python3 perf/image-size/fetch_samples.py                     # 표본 10장을 perf/image-size/samples/에 받는다 (약 35MB)
docker compose -p simply-slides-perf -f compose.yaml -f perf/image-load/compose.perf.yaml up -d --build --wait
python3 perf/image-size/measure.py perf/image-size/samples   # 파이썬 표준 라이브러리만 쓴다. 표를 Markdown으로 출력한다
docker compose -p simply-slides-perf -f compose.yaml -f perf/image-load/compose.perf.yaml down -v
```

- 프로젝트 이름(`-p simply-slides-perf`)을 따로 줘서 평소 쓰는 로컬 데이터(volume)와 섞이지 않게 한다. 포트(8080, 9000)는 같으므로 평소 쓰는 compose는 내려 둔다.
- `compose.perf.yaml`은 큰 이미지 측정의 것을 같이 쓴다. CPU를 2개로 묶고, 되풀이해도 IP별 업로드 주소 발급 한도(1분 60회)에 걸리지 않게 한도를 올린다.

## 표본

- [samples.tsv](samples.tsv)의 10장. Wikimedia Commons에 자유 라이선스로 공개된 휴대폰 원본 JPEG이다(iPhone 13·14, Galaxy S23, Pixel 7. 1,200만 화소 안팎, 가로 6장·세로 4장). 파일은 저장소에 넣지 않고 주소와 SHA-1만 둔다.
- 다른 사진으로 재려면 `perf/image-size/samples/`의 파일을 바꾸거나 다른 폴더를 인자로 준다. JPEG와 PNG만 읽는다(HEIC는 서비스가 받지 않는다). 이 폴더의 내용은 커밋되지 않는다.

## 브라우저가 줄여서 올리는 경우

화면은 올리기 전에 긴 변을 2048px로 줄인다(`image-upload.js`). 위 측정은 줄이지 않은 원본을 API로 바로 올린 값이다. 줄인 파일로 같은 측정을 하려면 macOS의 `sips`로 비슷하게 만든다(브라우저의 인코더와 같지는 않다).

```bash
mkdir -p /tmp/samples-2048
for f in perf/image-size/samples/*.jpg; do
  sips -Z 2048 -s format jpeg -s formatOptions 92 "$f" --out "/tmp/samples-2048/$(basename "$f")"
done
python3 perf/image-size/measure.py /tmp/samples-2048
```

## 되풀이할 때 알아 둘 것

- 서버는 내용 해시가 같은 파일을 다시 변환하지 않는다. 그래서 스크립트는 올릴 때마다 파일 끝에 임의의 16바이트를 붙여 해시만 바꾼다. JPEG와 PNG의 디코더는 끝 표시 뒤의 바이트를 읽지 않으므로 그림과 변환 결과는 같다(스크립트가 실행마다 WebP 용량이 같은지 확인한다). 표의 원본 용량은 붙이기 전의 값이다.
- 처리 시간은 상태를 0.02초마다 조회해서 잰다. 그만큼 길게 재질 수 있다.
- 처리 방식을 바꾼 뒤 다시 잴 때는 같은 표본, 같은 명령으로 잰다.
