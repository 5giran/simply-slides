package com.simplyslides.stock;

import org.jspecify.annotations.Nullable;

/**
 * 사진을 덱에 가져올 때 필요한 것: 내려받을 주소와 출처 표기. 서버 안에서만 쓰고(캐시에도 이 모양으로 둔다) 응답에는 나가지 않는다.
 *
 * @param downloadUrl 무료 API가 주는 가장 큰 사진(긴 변 최대 1280px)의 주소. 서명이 든 임시 주소다
 * @param authorName 작가 이름. Pixabay가 준 글자 그대로
 * @param authorUrl 작가의 Pixabay 페이지. https://pixabay.com/ 으로 시작하지 않으면 비어 있다
 * @param sourceUrl 사진의 Pixabay 페이지. 위와 같다
 */
public record StockOriginal(String downloadUrl, String authorName, @Nullable String authorUrl,
		@Nullable String sourceUrl) {
}
