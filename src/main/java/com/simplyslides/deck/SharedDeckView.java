package com.simplyslides.deck;

import java.util.List;

import com.simplyslides.image.ImageView;

/**
 * 공유 링크로 보는 덱 전체(읽기 전용). 편집 토큰, 해시, 버전 같은 편집 전용 정보는 넣지 않는다.
 * images에는 슬라이드가 실제로 쓰는 이미지만 들어 있다.
 */
public record SharedDeckView(String title, Theme theme, List<SlideView> slides, List<ImageView> images) {
}
