# 메모 초안의 LLM 호출 상한 측정

[성능 측정 계획](../../docs/perf-plan.md) 9번을 재는 도구. 결과는 [성능 측정 9](../../docs/performance.md)에 있다.

- 부하: 초안 요청 N개를 한 순간에 보낸다(스레드 N개가 모두 준비된 뒤 함께 출발). N은 20과 300이다. 300은 요청 스레드 수(톰캣 기본 200)보다 많게 잡은 값이다.
- 그동안 다른 스레드 4개가 덱 조회(`GET /api/p/{shareToken}`)를 0.05초 간격으로 계속 보낸다. 초안이 몰려도 다른 기능이 그대로 답하는지 본다.
- 외부: 가짜 LLM(`fake_llm.py`). 요청마다 3초 뒤에 규칙에 맞는 초안을 OpenAI 응답 모양으로 돌려주고, 받은 호출 수와 동시에 처리한 수의 최댓값을 센다. 실제 LLM은 부를 때마다 돈이 들고 응답 시간이 매번 다르다.
- 조건: 앱에 CPU 2개(`compose.perf.yaml`), 컨테이너 메모리 1g, 힙 512m(`.env`). 하루 횟수 상한은 측정할 때만 올린다(올리지 않으면 동시 실행이 아니라 횟수 제한을 재게 된다).
- 재는 것: 가짜 LLM이 받은 호출 수와 동시에 처리한 수의 최댓값, 초안 요청의 결과별 개수와 응답 시간, 그동안 덱 조회의 p50·p95·최대(부하가 없을 때의 값과 나란히).
- 초안 하나로 예열한 뒤 3번 잰다.

```bash
cp .env.example .env
docker compose -f compose.yaml -f perf/draft-load/compose.perf.yaml up -d --build --wait
python3 perf/draft-load/burst.py --drafts 20                            # 파이썬 표준 라이브러리만 쓴다
python3 perf/draft-load/burst.py --drafts 300
```

"개선 전"(동시 실행 상한 없음)은 같은 코드에서 상한만 1000으로 올려 잰다. 요청 스레드 수보다 큰 값이라 상한이 없는 것과 같다.

```bash
DRAFT_CONCURRENCY=1000 docker compose -f compose.yaml -f perf/draft-load/compose.perf.yaml up -d --wait
```

LLM이 늦게 답할 때 요청이 시간 상한(20초, 첫 호출 12초) 안에 끝나는지는 `timeout.py`로 잰다. 가짜 LLM의 지연과 답을 바꿔 가며 초안 요청을 하나씩 보내고, 응답과 걸린 시간, LLM 호출 수를 적는다. 1분 30초쯤 걸린다.

```bash
python3 perf/draft-load/timeout.py
```

- compose 프로젝트 이름이나 포트를 바꿔 띄웠으면 `--base`, `--fake`로 알려 준다(앱의 호스트 포트는 `APP_PORT`, 가짜 LLM은 `FAKE_LLM_PORT`, 기본 8090).
- 측정이 만든 덱은 그 compose의 DB에 남는다. 끝나면 `docker compose ... down -v`로 지운다.

## 글 다듬기와 함께 쓰는 상한 (계획 10번)

[성능 측정 계획](../../docs/perf-plan.md) 10번을 재는 도구. 결과는 [성능 측정 10](../../docs/performance.md)에 있다. 글 다듬기(`POST /api/deck/slides/{slideId}/polish`)는 메모 초안과 동시 실행 자리를 함께 쓴다. 같은 compose와 같은 가짜 LLM으로 잰다.

- 가짜 LLM은 요청이 바라는 출력 형식을 보고 답을 고른다. 글 다듬기면 받은 글의 첫 문장을 돌려준다(새 말을 지어내지 않으므로 서버의 검사를 통과한다). 호출 수와 동시에 처리한 수는 두 기능을 합쳐 센다.
- `polish_burst.py`는 덱 하나에 한 문장 장 하나를 만들고, 그 장의 다듬기 요청 N개(와 초안 요청 M개)를 한 순간에 보낸다. 덱 조회는 `burst.py`와 같은 방법으로 함께 보낸다.
- `polish_timeout.py`는 가짜 LLM의 지연과 답을 바꿔 가며 다듬기 요청을 하나씩 보낸다. 1분 30초쯤 걸린다.

```bash
python3 perf/draft-load/polish_burst.py --polishes 20                  # 다듬기만
python3 perf/draft-load/polish_burst.py --polishes 10 --drafts 10      # 초안과 섞어서
python3 perf/draft-load/polish_burst.py --polishes 300
python3 perf/draft-load/polish_timeout.py
```

