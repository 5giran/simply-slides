package com.simplyslides.image;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * 픽셀을 풀지 않고 파일 앞부분(헤더)에 적힌 가로세로만 읽는다.
 * 압축된 이미지는 파일 크기로 메모리 사용량을 알 수 없다. 1MB짜리 PNG가 풀면 1.2GB일 수 있다(압축 폭탄).
 * 풀기 전에 알 수 있는 것은 헤더의 가로 x 세로뿐이라서, 디코딩 여부를 이 값으로 정한다.
 */
final class ImageHeader {

	record Size(int width, int height) {

		long pixels() {
			return (long) width * height;
		}

	}

	private ImageHeader() {
	}

	static Size read(ImageFormat format, byte[] file) throws IOException {
		return switch (format) {
			case JPEG -> readWithImageIO("jpeg", file);
			case PNG -> readWithImageIO("png", file);
			case WEBP -> readWebp(file);
		};
	}

	// JDK의 JPEG·PNG 리더는 getWidth/getHeight를 부르면 헤더까지만 읽는다. 픽셀은 read()를 부를 때 푼다.
	private static Size readWithImageIO(String formatName, byte[] file) throws IOException {
		ImageReader reader = ImageIO.getImageReadersByFormatName(formatName).next();
		try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
			reader.setInput(input, true, true);
			return new Size(reader.getWidth(0), reader.getHeight(0));
		}
		finally {
			reader.dispose();
		}
	}

	/**
	 * JDK에는 WebP 리더가 없어서 직접 읽는다. 12번째 바이트부터 오는 첫 조각의 이름이 저장 방식을 말해 준다.
	 * (WebP Container Specification: VP8 = 손실, VP8L = 무손실, VP8X = 확장)
	 */
	private static Size readWebp(byte[] file) throws IOException {
		if (file.length < 30) {
			throw new IOException("WebP 헤더가 잘렸다");
		}
		String chunk = new String(file, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
		return switch (chunk) {
			// 손실: 프레임 헤더의 14비트 가로, 14비트 세로
			case "VP8 " -> new Size(littleEndian(file, 26, 2) & 0x3FFF, littleEndian(file, 28, 2) & 0x3FFF);
			// 무손실: 표시 바이트(0x2F) 다음 4바이트에 (가로-1) 14비트, (세로-1) 14비트
			case "VP8L" -> {
				int bits = littleEndian(file, 21, 4);
				yield new Size((bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1);
			}
			// 확장: 캔버스 (가로-1) 3바이트, (세로-1) 3바이트
			case "VP8X" -> new Size(littleEndian(file, 24, 3) + 1, littleEndian(file, 27, 3) + 1);
			default -> throw new IOException("알 수 없는 WebP 조각: " + chunk);
		};
	}

	private static int littleEndian(byte[] file, int offset, int length) {
		int value = 0;
		for (int i = 0; i < length; i++) {
			value |= (file[offset + i] & 0xFF) << (8 * i);
		}
		return value;
	}

}
