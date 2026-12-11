package com.simplyslides.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

/** 검색어 정규화, 언어 판단, 범위 검사 (docs/acceptance.md 4절 "검색"). */
class SearchQueryTests {

	@Test
	void 앞뒤_공백을_지우고_연속_공백을_하나로_줄이고_소문자로_바꾼다() {
		assertThat(SearchQuery.of(" Cat  ", 1)).isEqualTo(SearchQuery.of("cat", 1));
		assertThat(SearchQuery.of("  Yellow \t  FLOWER\n", 1).text()).isEqualTo("yellow flower");
		// 한글 자판에서 들어오는 전각 공백(U+3000)
		assertThat(SearchQuery.of("노란　　꽃", 1).text()).isEqualTo("노란 꽃");
	}

	@ParameterizedTest
	@CsvSource({ "노란 꽃, ko", "yellow flower, en", "서울 skyline, ko", "ㅋㅋ, ko", "café 2026, en", "東京, en" })
	void 검색어에_한글이_있으면_ko_없으면_en이다(String text, String lang) {
		assertThat(SearchQuery.of(text, 1).lang()).isEqualTo(lang);
	}

	@ParameterizedTest
	@ValueSource(ints = { 0, 26, -1 })
	void 페이지가_1에서_25_밖이면_VALIDATION_FAILED다(int page) {
		assertThatThrownBy(() -> SearchQuery.of("cat", page)).isInstanceOfSatisfying(ApiException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED));
	}

	@Test
	void 페이지_1과_25는_받는다() {
		assertThat(SearchQuery.of("cat", 1).page()).isEqualTo(1);
		assertThat(SearchQuery.of("cat", 25).page()).isEqualTo(25);
	}

	@Test
	void 검색어가_없거나_공백뿐이거나_100자를_넘으면_VALIDATION_FAILED다() {
		for (String text : new String[] { null, "", "   ", "a".repeat(101), "가".repeat(101) }) {
			assertThatThrownBy(() -> SearchQuery.of(text, 1)).isInstanceOfSatisfying(ApiException.class,
					e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED));
		}
	}

	@Test
	void 길이는_정규화한_뒤에_세고_100자까지_받는다() {
		assertThat(SearchQuery.of("  " + "a".repeat(100) + "  ", 1).text()).hasSize(100);
		assertThat(SearchQuery.of("가".repeat(100), 1).text()).hasSize(100);
	}

}
