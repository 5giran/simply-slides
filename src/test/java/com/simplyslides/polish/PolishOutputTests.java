package com.simplyslides.polish;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.simplyslides.polish.PolishOutput.Result;
import com.simplyslides.slide.Layout;
import com.simplyslides.slide.SlideContent.Statement;

/**
 * LLM 출력 검사 가운데 숫자 검사 (docs/acceptance.md 12절 【단위】). 스프링 컨텍스트 없이 돈다.
 * 서버가 "원문에 없는 내용이 생기지 않았다"에서 기계로 가려낼 수 있는 것은 숫자다. 어디까지 가려내는지를 여기에 적는다.
 */
class PolishOutputTests {

	// 원문 | 제안 | 통과하는가
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			3분기 매출은 작년 같은 분기보다 42% 늘었습니다  | 3분기 매출 42% 증가       | true
			3분기 매출은 작년 같은 분기보다 42% 늘었습니다  | 매출이 크게 늘었다         | true
			3분기 매출은 작년 같은 분기보다 42% 늘었습니다  | 3분기 매출 45% 증가       | false
			3분기 매출은 작년 같은 분기보다 42% 늘었습니다  | 4분기 매출 42% 증가       | false
			3분기 매출은 작년 같은 분기보다 42% 늘었습니다  | 매출 0.42배 증가          | false
			올해 가입자는 모두 1,200명이고 작년보다 늘었습니다 | 가입자 1200명            | true
			올해 가입자는 모두 1200명이고 작년보다 늘었습니다  | 가입자 1,200명           | true
			올해 가입자는 모두 1,200명이고 작년보다 늘었습니다 | 가입자 12,000명          | false
			출시일은 2026.01.05이고 그날부터 예약을 받습니다  | 1월 5일 출시             | true
			출시일은 2026.01.05이고 그날부터 예약을 받습니다  | 1월 6일 출시             | false
			평균 응답 시간이 3.5초에서 1.2초로 줄었습니다     | 응답 3.5초 → 1.2초       | true
			평균 응답 시간이 3.5초에서 1.2초로 줄었습니다     | 응답 시간 2.3초 단축       | false
			평균 응답 시간이 3.5초에서 1.2초로 줄었습니다     | 응답 시간 5.3초           | false
			오류 비율이 0.05%까지 내려가서 목표를 이뤘습니다   | 오류 0.5%                | false
			오류 비율이 0.05%까지 내려가서 목표를 이뤘습니다   | 오류 0.05%               | true
			매출이 42. 그리고 그다음 달에도 계속 늘었습니다    | 매출 42                  | true
			비용은 절반으로 줄었고 속도는 두 배가 되었습니다   | 비용 절반, 속도 두 배      | true
			비용은 절반으로 줄었고 속도는 두 배가 되었습니다   | 비용 50% 절감            | false
			""")
	void 원문에_없는_숫자가_하나라도_있으면_어긴_것이고_자릿수_쉼표를_다르게_써도_같은_숫자다(String original, String suggestion,
			boolean passes) {
		Result result = PolishOutput.parse(statement(original), "{\"texts\": [\"" + suggestion + "\"]}");

		assertThat(result.isValid()).isEqualTo(passes);
		if (!passes) {
			assertThat(result.violations()).containsExactly("texts[0]: NEW_NUMBER");
		}
	}

	@Test
	void 한글로_쓴_수가_바뀐_것은_가려내지_못한다() {
		// 검사의 한계를 적어 둔다. "절반"이 "두 배"로 바뀌어도 숫자가 없어서 통과한다. 그래서 결과는 제안이고 사람이 본다.
		Result result = PolishOutput.parse(statement("비용은 절반으로 줄었고 속도는 그대로입니다 정말로요"), "{\"texts\": [\"비용 두 배\"]}");

		assertThat(result.isValid()).isTrue();
	}

	@Test
	void 어긴_곳과_이유에는_출력의_글자가_들어가지_않는다() {
		Result result = PolishOutput.parse(statement("3분기 매출은 작년 같은 분기보다 42% 늘었습니다"),
				"{\"texts\": [\"비밀 표식 987654321 이 글은 원문보다 훨씬 길고 원문에 없는 숫자도 들어 있습니다\", \"\"]}");

		assertThat(result.isValid()).isFalse();
		assertThat(result.violations()).containsExactly("texts[0]: NOT_SHORTER", "texts[0]: NEW_NUMBER", "texts[1]: REQUIRED");
	}

	@Test
	void 통과한_글은_앞뒤_공백을_떼고_장으로_만든다() {
		Result result = PolishOutput.parse(statement("3분기 매출은 작년 같은 분기보다 42% 늘었습니다"),
				"{\"texts\": [\"  3분기 매출 42% 증가\\n\", \" 작년보다 늘었다 \"]}");

		assertThat(result.isValid()).isTrue();
		assertThat(result.slides()).extracting(slide -> slide.layout()).containsExactly(Layout.STATEMENT, Layout.STATEMENT);
		assertThat(result.slides()).extracting(slide -> slide.content())
			.containsExactly(new Statement("3분기 매출 42% 증가", null), new Statement("작년보다 늘었다", null));
	}

	private static PolishTarget statement(String text) {
		return new PolishTarget(Layout.STATEMENT, new Statement(text, null), text);
	}

}
