package com.simplyslides.slide;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 슬라이드의 이미지 칸 하나. 이미지는 덱 이미지 ID로 가리킨다.
 * 잘라낸 파일을 따로 만들지 않고 "보일 영역"만 좌표로 저장한다. 영역을 바꿔도 이미지를 다시 처리하지 않는다.
 *
 * @param imageId 이 덱의 덱 이미지 ID
 * @param fit 표시 방식. 생략하면 채우기(COVER)로 본다
 * @param crop 채우기에서 보일 영역. 생략하면 가운데 기준
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ImageSlot(Long imageId, Fit fit, Crop crop) {

	public enum Fit {

		/** 채우기: 칸을 꽉 채운다. 일부가 잘린다. */
		COVER,
		/** 전체 보이기: 원본 비율 그대로. 여백이 생긴다. */
		CONTAIN

	}

	/** 원본 이미지에서 보일 사각형. 네 값 모두 원본 크기에 대한 비율(0~1)이다. 왼쪽 위가 (0, 0). */
	public record Crop(Double x, Double y, Double width, Double height) {
	}

}
