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

	/** 완료 알림이나 가져오기 요청을 방금 받은 이미지. 처리 결과(파일)는 아직 없다. */
	public static ImageView processing(DeckImage image) {
		return new ImageView(image.getId(), ImageStatus.PROCESSING, null, image.getSource(), null, null, null, null,
				image.getAuthorName(), image.getAuthorUrl(), image.getSourceUrl());
	}

	public static ImageView of(DeckImage image, String publicBaseUrl) {
		return of(image, publicBaseUrl, Integer.MAX_VALUE);
	}

	/**
	 * 크기 하나만 내려 주는 모양(PDF 인쇄용): maxWidth 이하에서 가장 큰 크기. 원본이 작아 그런 크기가 없으면 가장 작은 것.
	 * 주소의 앞부분도 따로 받는다. 인쇄 화면을 여는 크롬은 다른 컨테이너라서, 브라우저가 쓰는 주소로는 닿지 못할 수 있다.
	 */
	public static ImageView forPrint(DeckImage image, String baseUrl, int maxWidth) {
		return of(image, baseUrl, maxWidth);
	}

	private static ImageView of(DeckImage image, String baseUrl, int maxWidth) {
		ImageFile file = image.getImageFile();
		boolean ready = image.getStatus() == ImageStatus.READY && file != null;
		List<Variant> variants = !ready ? null
				: widthsUpTo(file.variantWidths(), maxWidth).stream()
					.map(width -> new Variant(width, baseUrl + "/" + file.variantKey(width)))
					.toList();
		return new ImageView(image.getId(), image.getStatus(), image.getFailureReason(), image.getSource(),
				ready ? file.getWidth() : null, ready ? file.getHeight() : null,
				ready ? file.getDominantColor() : null, variants, image.getAuthorName(), image.getAuthorUrl(),
				image.getSourceUrl());
	}

	// 상한이 없으면(MAX_VALUE) 전부, 있으면 그 이하에서 가장 큰 것 하나. widths는 작은 것부터 정렬되어 있다.
	static List<Integer> widthsUpTo(List<Integer> widths, int maxWidth) {
		if (maxWidth == Integer.MAX_VALUE) {
			return widths;
		}
		return List.of(widths.stream().filter(width -> width <= maxWidth).reduce((smaller, larger) -> larger)
			.orElse(widths.getFirst()));
	}

}
