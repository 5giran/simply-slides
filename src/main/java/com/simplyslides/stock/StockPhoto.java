package com.simplyslides.stock;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 검색 결과의 사진 하나(응답에 그대로 나간다). 칸의 뜻은 docs/api.md "무료 소재 검색".
 * 주소는 모두 Pixabay의 것이다. 검색 결과를 잠깐 보여 주는 데만 쓴다(고른 사진은 서버가 내려받아 우리 저장소에 둔다).
 * 작가 이름은 Pixabay가 준 글자 그대로다. 화면은 텍스트로만 넣는다.
 *
 * @param thumbnailUrl 긴 변 150px. 유효 시간이 없는 주소
 * @param previewUrl 긴 변 640px. 24시간만 유효한 주소
 * @param width previewUrl 사진의 가로(비율을 잡는 데 쓴다)
 * @param height previewUrl 사진의 세로
 * @param authorUrl 작가의 Pixabay 페이지. https://pixabay.com/ 으로 시작하지 않으면 비운다
 * @param sourceUrl 사진의 Pixabay 페이지. 위와 같다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record StockPhoto(long id, String thumbnailUrl, String previewUrl, int width, int height, String authorName,
		@Nullable String authorUrl, @Nullable String sourceUrl) {
}
