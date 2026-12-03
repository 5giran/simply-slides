package com.simplyslides.slide;

/** 슬라이드 하나의 자리. 순서 변경 응답은 덱 전체의 이 목록이다(내용은 읽지 않는다). */
public record SlideOrder(long id, int position) {
}
