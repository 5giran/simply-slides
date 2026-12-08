package com.simplyslides.image;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.webp.WebpWriter;

/**
 * 원본 파일 → 크기별 WebP와 대표 색. 저장소도 DB도 모른다(바이트를 받아 바이트를 돌려준다).
 * 모든 이미지를 손실 WebP 하나로 통일한다. 원본이 PNG여도 같다.
 */
@Component
class ImageConverter {

	/**
	 * @param width 원본 가로(회전 정보가 있으면 바로 세운 뒤의 값)
	 * @param variants 가로 크기 → WebP 바이트. 원본보다 큰 크기는 없다.
	 */
	record Converted(int width, int height, String dominantColor, Map<Integer, byte[]> variants) {
	}

	private final WebpWriter webpWriter;

	private final long maxPixels;

	ImageConverter(ImageProperties properties) {
		this.webpWriter = WebpWriter.DEFAULT.withQ(properties.webpQuality());
		this.maxPixels = properties.maxPixels();
	}

	Converted convert(byte[] original) {
		ImageFormat format = ImageFormat.detect(original)
			.orElseThrow(() -> new ImageRejectedException(ImageFailureReason.UNSUPPORTED_FORMAT,
					"JPEG, PNG, WebP가 아닌 파일"));
		// 디코딩하기 전에 거른다. 디코딩을 시작하면 가로 x 세로만큼 메모리를 잡은 뒤라 이미 늦다.
		ImageHeader.Size size = readHeader(format, original);
		if (size.pixels() > maxPixels) {
			throw new ImageRejectedException(ImageFailureReason.PIXEL_LIMIT_EXCEEDED,
					"%dx%d는 픽셀 수 상한(%d)을 넘는다".formatted(size.width(), size.height(), maxPixels));
		}
		ImmutableImage image = decode(original);

		Map<Integer, byte[]> variants = new LinkedHashMap<>();
		ImmutableImage smallest = null;
		for (int variantWidth : ImageFile.variantWidths(image.width)) {
			ImmutableImage scaled = variantWidth == image.width ? image : image.scaleToWidth(variantWidth);
			variants.put(variantWidth, encode(scaled));
			if (smallest == null) {
				smallest = scaled;
			}
		}
		return new Converted(image.width, image.height, averageColor(smallest.awt()), variants);
	}

	private static ImageHeader.Size readHeader(ImageFormat format, byte[] original) {
		try {
			return ImageHeader.read(format, original);
		}
		catch (IOException | RuntimeException e) {
			throw new ImageRejectedException(ImageFailureReason.DECODE_FAILED, "헤더를 읽을 수 없다: " + e.getMessage());
		}
	}

	// 휴대폰 사진에 든 회전 정보(EXIF)는 불러올 때 반영된다. 결과는 눈에 보이는 방향 그대로다.
	private static ImmutableImage decode(byte[] original) {
		try {
			return ImmutableImage.loader().fromBytes(original);
		}
		catch (IOException | RuntimeException e) {
			throw new ImageRejectedException(ImageFailureReason.DECODE_FAILED, "이미지를 읽을 수 없다: " + e.getMessage());
		}
	}

	// cwebp를 외부 프로세스로 실행한다(README "WebP 인코딩"). 스레드가 인터럽트되면 프로세스를 끝내고 IOException을 던진다.
	private byte[] encode(ImmutableImage image) {
		try {
			return image.bytes(webpWriter);
		}
		catch (IOException e) {
			throw new IllegalStateException("WebP 변환 실패", e);
		}
	}

	/**
	 * 대표 색: 모든 픽셀의 평균 색(#rrggbb). 화면이 이미지가 오기 전에 자리를 이 색으로 채운다.
	 * 가장 작은 크기(가로 480 이하)에서 계산하므로 픽셀 수가 적다.
	 */
	private static String averageColor(BufferedImage image) {
		long red = 0;
		long green = 0;
		long blue = 0;
		for (int y = 0; y < image.getHeight(); y++) {
			for (int x = 0; x < image.getWidth(); x++) {
				int rgb = image.getRGB(x, y);
				red += (rgb >> 16) & 0xFF;
				green += (rgb >> 8) & 0xFF;
				blue += rgb & 0xFF;
			}
		}
		long pixels = (long) image.getWidth() * image.getHeight();
		return "#%02x%02x%02x".formatted(red / pixels, green / pixels, blue / pixels);
	}

}
