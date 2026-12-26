package com.simplyslides.polish;

import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.llm.LlmClient.Completion;
import com.simplyslides.llm.LlmProperties;
import com.simplyslides.llm.LlmSlots;
import com.simplyslides.polish.PolishOutput.SuggestedSlide;
import com.simplyslides.slide.SlideService;

/**
 * 한 장의 글을 다듬는 제안을 만든다(docs/spec.md "글 다듬기"). 두 번째 LLM 기능이고, 메모 초안(DraftService)과 같은 규칙과 상한 안에 있다.
 * 요청 하나가 지나는 순서:
 * 1. 장을 읽고 다듬을 수 있는 장인지 본다(레이아웃, 글 길이). 아니면 400이나 404. 아무것도 세지 않는다.
 * 2. API 키가 없으면 503(POLISH_UNAVAILABLE). 아무것도 세지 않는다.
 * 3. 자리(동시 실행 수)를 잡는다. 없으면 기다리지 않고 503(QUEUE_FULL). 자리는 메모 초안과 함께 쓴다(LlmSlots).
 * 4. 하루 횟수를 센다(IP → 서비스 전체). 통은 메모 초안과 따로다. 여기까지 온 요청만 LLM을 부른다.
 * 5. LLM을 부르고 출력을 검사한다. 어겼으면 어긴 곳을 알려 한 번만 다시 부른다. 또 어기면 503(POLISH_INVALID).
 * 자리는 어떤 경우에도 돌려준다(finally).
 * 아무것도 저장하지 않는다. 돌려주는 것은 제안이고, 받아들이면 화면이 슬라이드 수정·추가 API를 부른다.
 * 덱 버전 검사와 레이아웃 검증은 그 API가 한다.
 * 이 클래스에는 @Transactional이 없다. DB는 1번에서 장을 읽을 때만 쓰고(SlideService.get), LLM을 기다리는 동안 커넥션을 쥐지 않는다.
 */
@Service
public class PolishService {

	private static final Logger log = LoggerFactory.getLogger(PolishService.class);

	/**
	 * 제안.
	 *
	 * @param text 서버가 읽어 LLM에 보낸 글(저장된 글)
	 * @param slides 제안의 장. 1개면 줄인 것, 2개면 두 장으로 나눈 것
	 */
	public record Suggestion(String text, List<SuggestedSlide> slides) {
	}

	private final PolishLlmClient llm;

	private final PolishQuota quota;

	private final SlideService slideService;

	private final LlmProperties properties;

	private final LlmSlots slots;

	PolishService(PolishLlmClient llm, PolishQuota quota, SlideService slideService, LlmProperties properties,
			LlmSlots slots) {
		this.llm = llm;
		this.quota = quota;
		this.slideService = slideService;
		this.properties = properties;
		this.slots = slots;
	}

	public Suggestion suggest(long deckId, long slideId, String remoteAddr) {
		long startedNanos = System.nanoTime();
		PolishTarget target = PolishTarget.of(slideService.get(deckId, slideId));
		if (!llm.hasKey()) {
			throw new ApiException(ErrorCode.POLISH_UNAVAILABLE, "지금은 글 다듬기를 쓸 수 없습니다.", properties.retryAfter());
		}
		if (!slots.tryAcquire()) {
			throw new ApiException(ErrorCode.QUEUE_FULL, "지금 AI를 쓰는 요청이 많습니다. 잠시 뒤에 다시 시도해 주세요.",
					properties.retryAfter());
		}
		try {
			quota.count(remoteAddr);
			return suggestAndLog(target, startedNanos);
		}
		finally {
			slots.release();
		}
	}

	// 로그에는 숫자만 남긴다(글 길이, 제안의 장 수, 호출 수, 토큰 수, 걸린 시간). 글과 출력의 글자는 남기지 않는다.
	private Suggestion suggestAndLog(PolishTarget target, long startedNanos) {
		LlmUsage usage = new LlmUsage();
		try {
			List<SuggestedSlide> slides = polish(target, startedNanos, usage);
			log.info("글 다듬기 제안함: 글 {}자, 제안 {}장, LLM 호출 {}번(입력 {} + 출력 {} 토큰), {}ms", target.text().length(),
					slides.size(), usage.calls, usage.inputTokens, usage.outputTokens, elapsed(startedNanos).toMillis());
			return new Suggestion(target.text(), slides);
		}
		catch (ApiException failed) {
			log.warn("글 다듬기 실패({}): 글 {}자, LLM 호출 {}번(입력 {} + 출력 {} 토큰), {}ms", failed.getErrorCode(),
					target.text().length(), usage.calls, usage.inputTokens, usage.outputTokens,
					elapsed(startedNanos).toMillis());
			throw failed;
		}
	}

	/** LLM 호출은 많아야 두 번이다. 두 번을 합쳐 요청이 시작된 때부터 properties.timeout()을 넘지 않는다. */
	private List<SuggestedSlide> polish(PolishTarget target, long startedNanos, LlmUsage usage) {
		usage.calls++;
		Completion first = llm.polish(target.text(), properties.firstCallTimeout());
		usage.add(first);
		PolishOutput.Result result = PolishOutput.parse(target, first.text());
		if (result.isValid()) {
			return result.slides();
		}

		// 다시 요청에는 남은 시간만 준다.
		Duration left = properties.timeout().minus(elapsed(startedNanos));
		if (!left.isPositive()) {
			throw new ApiException(ErrorCode.POLISH_TIMEOUT, "제안을 만드는 데 시간이 너무 오래 걸립니다. 잠시 뒤에 다시 시도해 주세요.",
					properties.retryAfter());
		}
		log.info("글 다듬기: 첫 출력이 검사를 어겨 다시 요청함: {}", result.violations());
		usage.calls++;
		Completion second = llm.repolish(target.text(), first.text(), result.violations(), left);
		usage.add(second);
		result = PolishOutput.parse(target, second.text());
		if (result.isValid()) {
			return result.slides();
		}
		log.info("글 다듬기: 다시 받은 출력도 검사를 어김: {}", result.violations());
		// Retry-After를 주지 않는다. 같은 글을 그대로 다시 보내도 같은 결과일 가능성이 높다.
		throw new ApiException(ErrorCode.POLISH_INVALID, "이 글로는 제안을 만들지 못했습니다. 글을 직접 고쳐 주세요.");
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
