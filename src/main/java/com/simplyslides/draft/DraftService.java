package com.simplyslides.draft;

import java.time.Duration;
import java.util.concurrent.Semaphore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.deck.DeckService;
import com.simplyslides.deck.DeckService.CreatedDeck;
import com.simplyslides.draft.DraftLlmClient.Completion;
import com.simplyslides.draft.DraftOutput.Draft;

/**
 * 메모로 덱 초안을 만든다(docs/spec.md "메모로 시작하기"). 외부 LLM 호출을 서비스의 규칙과 상한 안에 두는 곳이다.
 * 요청 하나가 지나는 순서:
 * 1. API 키가 없으면 503(DRAFT_UNAVAILABLE). 아무것도 세지 않는다.
 * 2. 자리(동시 실행 수)를 잡는다. 없으면 기다리지 않고 503(QUEUE_FULL). 아무것도 세지 않는다.
 * 3. 하루 횟수를 센다(IP → 서비스 전체). 여기까지 온 요청만 LLM을 부르므로 센 수가 곧 LLM까지 간 요청 수다.
 * 4. LLM을 부르고 출력을 검사한다. 어겼으면 어긴 곳을 알려 한 번만 다시 부른다. 또 어기면 503(DRAFT_INVALID).
 * 5. 검사를 통과한 초안만 덱과 장으로 저장한다(DeckService.create, 한 트랜잭션).
 * 자리는 어떤 경우에도 돌려준다(finally).
 * 이 클래스에는 @Transactional이 없다. LLM을 기다리는 동안(최대 20초) DB 커넥션을 쥐지 않으려는 것이다.
 * DB는 5번에서만 쓴다.
 */
@Service
public class DraftService {

	private static final Logger log = LoggerFactory.getLogger(DraftService.class);

	private final DraftLlmClient llm;

	private final DraftQuota quota;

	private final DeckService deckService;

	private final DraftProperties properties;

	// 동시에 LLM을 부르는 요청 수. 기다리는 줄이 없다: 사용자가 화면 앞에서 기다리는 요청이라 줄에 세워 두면 시간 상한만 넘긴다.
	private final Semaphore slots;

	DraftService(DraftLlmClient llm, DraftQuota quota, DeckService deckService, DraftProperties properties) {
		this.llm = llm;
		this.quota = quota;
		this.deckService = deckService;
		this.properties = properties;
		this.slots = new Semaphore(properties.concurrency());
	}

	public CreatedDeck create(String memo, String remoteAddr) {
		long startedNanos = System.nanoTime();
		if (!llm.hasKey()) {
			throw new ApiException(ErrorCode.DRAFT_UNAVAILABLE, "지금은 메모로 시작하기를 쓸 수 없습니다.", properties.retryAfter());
		}
		if (!slots.tryAcquire()) {
			throw new ApiException(ErrorCode.QUEUE_FULL, "지금 초안을 만드는 요청이 많습니다. 잠시 뒤에 다시 시도해 주세요.",
					properties.retryAfter());
		}
		try {
			quota.count(remoteAddr);
			return draftAndSave(memo, startedNanos);
		}
		finally {
			slots.release();
		}
	}

	// 로그에는 숫자만 남긴다(메모 길이, 장 수, 호출 수, 토큰 수, 걸린 시간). 메모와 출력의 글자는 남기지 않는다.
	private CreatedDeck draftAndSave(String memo, long startedNanos) {
		LlmUsage usage = new LlmUsage();
		try {
			Draft draft = draft(memo, startedNanos, usage);
			CreatedDeck created = deckService.create(draft.title(), draft.title(), draft.slides());
			log.info("메모 초안 만듦: 메모 {}자, 본문 {}장, LLM 호출 {}번(입력 {} + 출력 {} 토큰), {}ms", memo.length(),
					draft.slides().size(), usage.calls, usage.inputTokens, usage.outputTokens, elapsed(startedNanos).toMillis());
			return created;
		}
		catch (ApiException failed) {
			log.warn("메모 초안 실패({}): 메모 {}자, LLM 호출 {}번(입력 {} + 출력 {} 토큰), {}ms", failed.getErrorCode(), memo.length(),
					usage.calls, usage.inputTokens, usage.outputTokens, elapsed(startedNanos).toMillis());
			throw failed;
		}
	}

	/** LLM 호출은 많아야 두 번이다. 두 번을 합쳐 요청이 시작된 때부터 properties.timeout()을 넘지 않는다. */
	private Draft draft(String memo, long startedNanos, LlmUsage usage) {
		usage.calls++;
		Completion first = llm.draft(memo, properties.firstCallTimeout());
		usage.add(first);
		DraftOutput.Result result = DraftOutput.parse(first.text());
		if (result.isValid()) {
			return result.draft();
		}

		// 다시 요청에는 남은 시간만 준다.
		Duration left = properties.timeout().minus(elapsed(startedNanos));
		if (!left.isPositive()) {
			throw new ApiException(ErrorCode.DRAFT_TIMEOUT, "초안을 만드는 데 시간이 너무 오래 걸립니다. 잠시 뒤에 다시 시도해 주세요.",
					properties.retryAfter());
		}
		log.info("메모 초안: 첫 출력이 규칙을 어겨 다시 요청함: {}", result.violations());
		usage.calls++;
		Completion second = llm.redraft(memo, first.text(), result.violations(), left);
		usage.add(second);
		result = DraftOutput.parse(second.text());
		if (result.isValid()) {
			return result.draft();
		}
		log.info("메모 초안: 다시 받은 출력도 규칙을 어김: {}", result.violations());
		// Retry-After를 주지 않는다. 같은 메모를 그대로 다시 보내도 같은 결과일 가능성이 높다.
		throw new ApiException(ErrorCode.DRAFT_INVALID, "메모를 발표자료로 나누지 못했습니다. 메모를 고쳐서 다시 시도하거나 직접 만들어 주세요.");
	}

	private static Duration elapsed(long startedNanos) {
		return Duration.ofNanos(System.nanoTime() - startedNanos);
	}

	// 요청 하나가 LLM에 쓴 것. 실패한 호출도 호출 수에는 들어간다.
	private static final class LlmUsage {

		int calls;

		int inputTokens;

		int outputTokens;

		void add(Completion completion) {
			inputTokens += completion.inputTokens();
			outputTokens += completion.outputTokens();
		}

	}

}
