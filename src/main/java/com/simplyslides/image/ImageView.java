package com.simplyslides.image;

import java.util.List;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 응답에 나가는 덱 이미지 하나. 슬라이드 내용은 이 id로 이미지를 가리킨다.
 * 가로세로와 대표 색을 함께 내려서, 화면이 이미지가 오기 전에 자리와 색을 먼저 잡는다.
 * 크기별 주소(variants)는 READY일 때만 있다. 값이 없는 칸은 JSON에 쓰지 않는다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ImageView(long id, ImageStatus status, @Nullable String failureReason, ImageSource source,
		@Nullable Integer width, @Nullable Integer height, @Nullable String dominantColor,
		@Nullable List<Variant> variants, @Nullable String authorName, @Nullable String authorUrl,
		@Nullable String sourceUrl) {

	public record Variant(int width, String url) {
	}

	/** 완료 알림을 방금 받은 이미지. 처리 결과(파일)는 아직 없다. */
	public static ImageView processing(DeckImage image) {
		return new ImageView(image.getId(), ImageStatus.PROCESSING, null, image.getSource(), null, null, null, null,
				image.getAuthorName(), image.getAuthorUrl(), image.getSourceUrl());
	}

	public static ImageView of(DeckImage image, String publicBaseUrl) {
		ImageFile file = image.getImageFile();
		boolean ready = image.getStatus() == ImageStatus.READY && file != null;
		List<Variant> variants = !ready ? null
				: file.variantWidths()
					.stream()
					.map(width -> new Variant(width, publicBaseUrl + "/" + file.variantKey(width)))
					.toList();
		return new ImageView(image.getId(), image.getStatus(), image.getFailureReason(), image.getSource(),
				ready ? file.getWidth() : null, ready ? file.getHeight() : null,
				ready ? file.getDominantColor() : null, variants, image.getAuthorName(), image.getAuthorUrl(),
				image.getSourceUrl());
	}

}
