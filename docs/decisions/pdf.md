# 설계 결정: PDF 내보내기

## PDF 내보내기: 가장 비싼 작업을 격리하고 상한을 둔다 (#14)
- 흐름: `POST /api/deck/pdf`는 작업을 만들고 202와 작업 ID를 바로 돌려준다. 대기열의 스레드가 Gotenberg에 주소 하나를 넘기면, 크롬이 우리 인쇄 화면(`/print#{렌더링 토큰}`)을 열고 `GET /api/print`로 데이터를 받아 화면과 같은 그리기 모듈로 그린다. 만들어진 PDF를 저장소에 올리면 READY다. 화면은 `GET /api/deck/pdf/{jobId}`로 상태를 묻는다([PdfService](../../src/main/java/com/simplyslides/pdf/PdfService.java), [PdfRenderer](../../src/main/java/com/simplyslides/pdf/PdfRenderer.java)).
  - 왜 비동기인가: 렌더링은 30장 덱에 1초쯤이고 상한이 60초다. 요청 하나가 그동안 응답을 기다리게 하면 줄 선 시간까지 더해져 브라우저나 프록시가 먼저 끊는다. 작업 ID를 주면 화면이 "만드는 중"을 보여 주고, 끊겨도 같은 ID로 이어서 묻는다.
- 상한([application.properties](../../src/main/resources/application.properties)의 `app.pdf.*`): 동시에 1개, 기다리는 것 5개, 한 번에 60초. 대기열은 이미지 처리와 같은 JDK `ThreadPoolExecutor`다([PdfQueue](../../src/main/java/com/simplyslides/pdf/PdfQueue.java)).
  - 왜 동시 1개인가: 크롬의 메모리는 동시에 그리는 수만큼 는다. 30장 덱으로 재면 Gotenberg 최대 메모리가 1개 441MiB, 2개 697MiB, 3개 927MiB(상한 1GiB)였고, 10개가 모두 끝나는 시간은 거의 같았다([성능 측정 8](../performance.md#8-pdf-생성)). 늘려서 얻는 것이 없고 잃는 것은 여유다.
  - Gotenberg 쪽도 같은 숫자로 묶는다([compose.yaml](../../compose.yaml)): `CHROMIUM_MAX_CONCURRENCY=1`(기본 6), `API_TIMEOUT=65s`(기본 30초). 앱이 60초에 손을 뗀 렌더링이 Gotenberg 안에서 아직 돌고 있어도 다음 렌더링과 겹치지 않는다.
  - 감수한 것: 앱이 손을 뗀 뒤에도 그 렌더링은 Gotenberg의 상한(65초)까지 돌 수 있고, 다음 작업은 그동안 Gotenberg 안에서 기다리며 자기 60초를 쓴다. 대기열이 메모리에 있어서 서버를 늘리면 "동시 1개"가 서버마다 따로 적용된다.
- 가득 차면 받지 않는다: 503 `QUEUE_FULL`과 `Retry-After: 10`. 이미 만든 작업 행은 FAILED(`QUEUE_FULL`)로 남기고, 다음 요청이 그 행을 다시 줄 세운다.
- 덱 버전마다 PDF 하나: `pdf_export`의 유니크 키 `(deck_id, deck_version)`가 정한다. 행을 넣다가 유니크 키에 걸리면 먼저 들어간 행을 읽어 그 작업 ID를 돌려준다. 동시에 온 두 요청은 잠금 없이 같은 작업을 받는다. READY면 렌더링 없이 다운로드 주소만 새로 만들어 200으로 준다(2ms, 첫 요청은 약 1초).
  - 실패한 작업을 다시 요청하면 행을 지우지 않고 `UPDATE ... WHERE status = 'FAILED'`로 QUEUED로 되돌린다. 1행을 바꾼 요청만 대기열에 넣으므로 동시에 다시 눌러도 한 번만 그린다. 행을 지우고 새로 넣으면 작업 ID가 바뀌어, 화면이 묻고 있던 ID가 404가 된다.
  - 상태는 모두 조건부 UPDATE로 바꾼다(QUEUED → RENDERING → READY, FAILED는 끝나지 않은 행만). 늦게 끝난 스레드가 이미 정해진 상태를 덮어쓰지 못한다.
- 다시 시작: 서버가 시작할 때 QUEUED·RENDERING으로 남은 행을 FAILED(`INTERRUPTED`)로 바꾼다. 대기열이 메모리에 있어서 그 행을 처리할 스레드는 이제 없다. 그대로 두면 같은 버전의 요청이 끝나지 않는 작업을 계속 돌려받는다. 다시 요청하면 같은 행이 다시 줄을 선다.
  - 서버가 두 대 이상이면 다른 서버가 그리는 중인 작업까지 실패로 바꾼다(이미지 처리와 같은 한계).
- 처리 중인 이미지가 있으면 409 `IMAGES_PROCESSING`이다. 그 사진이 빠진 PDF가 그 버전의 PDF로 굳는 것을 막는다.
- 인쇄용 조회의 쿼리는 슬라이드 수와 무관하게 3개다(덱, 슬라이드, 이미지. 10장과 100장 모두 3). 이미지 주소는 1080 크기 하나만 준다.
  - 이것 때문에 편집 토큰 필터를 편집 API(`/api/deck` 아래)에서만 돌게 좁혔다. 그전에는 `Authorization: Bearer`가 있으면 어느 경로에서든 그 값으로 덱을 찾아서, 렌더링 토큰을 들고 온 인쇄용 조회에 쓸모없는 쿼리가 하나 더 나갔다.
- 테스트: 완료 조건 문장마다 하나씩 [PdfApiTests](../../src/test/java/com/simplyslides/pdf/PdfApiTests.java)에 있다. 여기서는 Gotenberg 호출을 가짜 크롬으로 바꿔 순서와 시간을 테스트가 정한다(60초를 기다리지 않는다. 시간 초과는 답이 늦은 가짜 서버와 1초 상한으로 확인한다). 진짜 크롬으로만 알 수 있는 것은 [PdfRenderTests](../../src/test/java/com/simplyslides/pdf/PdfRenderTests.java)가 본다: 만든 PDF를 PDFBox로 열어 쪽 수, 첫 쪽의 제목 글자, 960x540pt(16:9), Pretendard, 1080 사진을 확인한다. PDFBox는 테스트에서만 쓴다.

## PDF: 렌더링 토큰은 "어느 작업의 어느 덱 버전"인지에 묶는다 (#14)
- 크롬은 편집 토큰을 모른다. 대신 2분짜리 1회용 렌더링 토큰을 받는다. 토큰은 주소의 `#` 뒤에 있어서 서버로 가지 않고 어떤 접근 로그에도 남지 않는다. 인쇄 화면이 읽어 `Authorization` 헤더로 보낸다. Gotenberg에 넘기는 주소는 앱 로그에 찍지 않는다.
- 저장: Redis에 키 `pdf:render:{토큰의 SHA-256}`, 값 `작업 ID:덱 ID:덱 버전`, 만료 2분([RenderTokens](../../src/main/java/com/simplyslides/pdf/RenderTokens.java)). 편집·공유 토큰처럼 원문은 저장하지 않는다.
- 발급 시점은 요청을 받을 때가 아니라 렌더링을 시작할 때다. 요청 때 만들면 줄에서 기다리는 시간(최대 5개 x 60초)이 만료 시간을 깎아서, 차례가 왔을 때 이미 죽은 토큰일 수 있다.
- 1회용: `GETDEL` 한 명령으로 읽으면서 지운다. `GET` 다음에 `DEL`을 따로 보내면 그 사이에 온 두 번째 요청도 읽을 수 있다.
- 덱 버전: 인쇄용 조회는 토큰에 적힌 버전과 지금 덱 버전이 같을 때만 데이터를 준다. 다르면 412이고 작업은 FAILED(`DECK_CHANGED`)가 된다.
  - 없으면 생기는 일: 줄에서 기다리는 사이에 덱이 고쳐지면 "버전 3의 PDF" 행에 버전 4의 내용이 저장된다. 버전 3으로 요청한 사람도, 나중에 버전 3 캐시를 받는 사람도 다른 내용을 받는다.
  - 버전 확인과 슬라이드 읽기는 읽기 전용 트랜잭션 하나에서 한다. MySQL의 기본 격리 수준(REPEATABLE READ)에서는 첫 조회 시점의 모습을 끝까지 보므로, 두 쿼리 사이에 수정이 끼어들어도 버전과 내용이 어긋나지 않는다.
  - 작업을 꺼낼 때도 한 번 비교해서, 이미 달라졌으면 크롬을 띄우지 않고 실패로 끝낸다. 화면은 이 이유를 받으면 "다시 만들기"를 권한다.
- 감수한 것: Redis가 내려가 있으면 PDF를 만들 수 없다(토큰을 만들지 못해 FAILED).

## PDF: 빈 PDF를 READY로 저장하지 않는다 (#14)
- 문제: 크롬은 화면이 데이터를 받지 못해도 "빈 화면의 PDF"를 200으로 돌려준다. 틀린 토큰으로 인쇄 화면을 열어 실제로 빈 한 쪽짜리 PDF가 나오는 것을 먼저 확인했다. 그대로 저장하면 그 버전의 PDF는 계속 빈 파일이다.
- 세 군데에서 막는다.
  1. 인쇄 화면([print.js](../../src/main/resources/static/js/print.js))은 글꼴과 모든 이미지를 받은 뒤에 준비 신호(`window.printStatus`)를 주고, 실패하면 예외를 던진다. Gotenberg는 이 신호를 기다렸다가 인쇄한다(`waitForExpression`).
  2. Gotenberg 요청에 실패 조건 셋을 건다([GotenbergClient](../../src/main/java/com/simplyslides/pdf/GotenbergClient.java)): 리소스가 4xx·5xx로 답함, 리소스를 받지 못함, 화면이 예외를 던짐. 하나라도 걸리면 PDF 대신 409가 온다.
  3. 서버는 렌더링이 끝난 뒤 렌더링 토큰이 쓰였는지 본다. 남아 있으면 화면이 데이터를 읽지 않았다는 뜻이라 실패로 끝낸다. 응답이 `%PDF-`로 시작하는지도 본다.
- 확인: 저장소에 파일이 없는 이미지를 넣은 덱은 FAILED(`RENDER_FAILED`)가 되고 파일 키가 비어 있다. 틀린 토큰으로 연 인쇄 화면은 Gotenberg가 409로 답한다([PdfRenderTests](../../src/test/java/com/simplyslides/pdf/PdfRenderTests.java)).

## PDF 파일: 비공개 버킷에 두고 5분짜리 주소로 받는다 (#14)
- 파일은 비공개 버킷의 `pdfs/{덱 ID}/{덱 버전}.pdf`다. 상태를 조회할 때마다 5분짜리 presigned GET 주소를 새로 만들어 준다([PdfStorage](../../src/main/java/com/simplyslides/pdf/PdfStorage.java)). 서명은 계산일 뿐이라 저장소에 요청이 가지 않는다.
  - 왜 공개 버킷이 아닌가: 공개 이미지의 키는 내용 해시라서 추측할 수 없지만, PDF의 키는 덱 ID와 버전이라 추측할 수 있다. 공개하면 공유 링크 없이도 덱 내용이 통째로 열린다.
  - 왜 앱이 파일을 전달하지 않는가: 수 MB 파일이 앱 메모리와 nginx를 지나가게 된다. 업로드와 같은 이유로 저장소에서 바로 받는다.
- 파일 이름은 덱 제목이다. 올릴 때 `Content-Disposition`을 파일에 함께 저장한다(한글은 `filename*=UTF-8''...`, 파일 이름에 쓸 수 없는 글자는 `_`). 제목을 바꾸면 덱 버전이 오르므로 한 버전의 파일 이름은 하나다.
- 감수한 것: 예전 버전의 PDF 파일을 지우지 않아서 덱을 고쳐 내보낼 때마다 파일이 쌓인다(정리는 #21). 주소가 새면 5분 동안은 누구나 받을 수 있다.

## PDF: Gotenberg가 열 수 있는 주소를 묶는다 (#14)
- Gotenberg는 포트를 바깥에 열지 않는다([compose: 호스트 포트는 app만 연다](infra.md#compose-호스트-포트는-app만-연다)). 여기에 크롬이 열 수 있는 주소의 허용 목록을 더했다(`CHROMIUM_ALLOW_LIST`): 우리 인쇄 화면과 이미지 주소뿐이고, 화면이 부르는 하위 리소스에도 적용된다.
  - 왜: 화면에 들어가는 주소는 모두 서버가 만든다. 그래도 어딘가로 다른 주소가 섞여 들면 크롬이 내부망(MySQL, Redis, 클라우드 메타데이터 주소)을 대신 찔러 주는 통로가 된다.
- nginx는 `/print`, `/print.html`, `/api/print`를 404로 끝낸다. 크롬은 내부망에서 앱으로 바로 오므로 바깥에서 올 일이 없는 경로다. 열려 있어도 렌더링 토큰 없이는 읽을 것이 없으니 두 번째 방어다([NginxProxyTests](../../src/test/java/com/simplyslides/deploy/NginxProxyTests.java)).
- 한계: 허용 목록은 정규식인데 이미지 주소(`IMAGE_PUBLIC_BASE_URL`)를 그대로 넣는다. 주소의 점(`.`)이 "아무 글자"로 읽혀서 목록이 조금 넓다.

## 덱이 없어진 PDF 파일: DB가 아니라 저장소를 읽어서 찾는다 (#21)
- 문제: 덱이 지워지면(사용자가 지웠든 예약 정리가 지웠든) PDF 작업 행은 FK로 함께 지워지고, 저장소의 파일(`pdfs/{덱 ID}/{덱 버전}.pdf`)만 남는다. 어느 파일이 남았는지 DB에는 기록이 없다.
- 고른 것: 예약 작업([PdfFileCleanupJob](../../src/main/java/com/simplyslides/pdf/PdfFileCleanupJob.java))이 저장소의 PDF 파일 이름을 읽어, 이름에 적힌 덱 ID의 덱이 없으면 지운다.
  - 대안 1: 덱을 지우기 전에 그 덱의 파일을 먼저 지운다. 남는 파일이 처음부터 없다. 대신 덱을 지우는 두 곳(사용자의 삭제, 예약 정리)이 모두 저장소 호출을 기다리고, 저장소가 실패한 뒤 덱이 지워지면 남은 파일을 다시 찾을 방법이 없다. 이미 남아 있는 파일도 치우지 못한다.
  - 대안 2: 저장소의 수명 규칙으로 오래된 PDF를 지운다. 코드가 없다. 대신 살아 있는 덱의 READY인 작업이 없는 파일을 가리키게 된다.
- 한 번 실행에 500개만 읽는다(목록 호출 한 번, 덱이 있는지 보는 쿼리 한 번). 다음 실행은 읽던 곳 다음부터 읽고, 끝까지 읽으면 처음으로 돌아간다.
  - 왜: 파일이 얼마나 쌓여 있든 한 번의 일이 묶여 있다. 하루에 12,000개를 훑는다.
  - 읽던 곳은 메모리에만 둔다. 서버가 다시 뜨면 처음부터 읽을 뿐이다.
- 확인과 삭제 사이에 잠금이 없다. "덱이 없다"는 판단이 뒤집히지 않기 때문이다. 덱 ID는 다시 쓰이지 않고(AUTO_INCREMENT), PDF 파일은 덱이 생긴 뒤에만 만들어진다. 확인할 때 살아 있던 덱이 그 뒤에 지워지면 다음에 훑을 때 지운다.
- 이름이 우리 모양이 아닌 파일은 지우지 않는다. 주인을 알 수 없는 것을 지우는 쪽보다 남기는 쪽이 안전하다.
- 저장소나 DB가 안 되면 그 실행을 멈추고, 읽던 곳을 옮기지 않는다. 다음 실행이 같은 곳부터 다시 한다. 한 번 실행의 시간 상한(1분)에 걸렸을 때도 같다.
- 감수한 것
  - 살아 있는 덱의 예전 버전 PDF는 지우지 않는다. 덱을 고칠 때마다 PDF를 받으면 버전마다 파일이 남는다. 덱이 지워질 때 함께 치워진다.
  - 파일을 하나씩 지운다(호출 하나에 파일 하나). 지울 것이 한꺼번에 많으면 시간 상한에 걸려 여러 번에 나눠 지운다.
  - 지워진 덱의 파일이 저장소에서 사라지기까지 시간이 걸린다(전체를 한 바퀴 훑는 시간).
- 확인: [PdfFileCleanupTests](../../src/test/java/com/simplyslides/pdf/PdfFileCleanupTests.java)(MinIO에 파일을 직접 올려 두고 본다), 저장소가 실패할 때는 [PdfFileCleanupJobTests](../../src/test/java/com/simplyslides/pdf/PdfFileCleanupJobTests.java)(가짜 저장소). 운영 저장소(R2)에서 목록 읽기와 삭제가 되는지는 켜기 전에 손으로 확인한다([operations.md](../operations.md#오래된-덱과-쓰이지-않는-파일-정리)).
