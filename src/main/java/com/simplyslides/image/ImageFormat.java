package com.simplyslides.image;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * 받는 이미지 형식. 확장자나 요청의 Content-Type은 보내는 쪽이 마음대로 적을 수 있어서,
 * 파일 앞부분의 고정된 바이트(매직 바이트)로 실제 형식을 판단한다.
 */
enum ImageFormat {

	JPEG, PNG, WEBP;

	private static final byte[] PNG_SIGNATURE = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' };

	static Optional<ImageFormat> detect(byte[] file) {
		if (startsWith(file, 0, new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF })) {
			return Optional.of(JPEG);
		}
		if (startsWith(file, 0, PNG_SIGNATURE)) {
			return Optional.of(PNG);
		}
		// RIFF{파일 크기 4바이트}WEBP
		if (startsWith(file, 0, ascii("RIFF")) && startsWith(file, 8, ascii("WEBP"))) {
			return Optional.of(WEBP);
		}
		return Optional.empty();
	}

	private static boolean startsWith(byte[] file, int offset, byte[] signature) {
		if (file.length < offset + signature.length) {
			return false;
		}
		for (int i = 0; i < signature.length; i++) {
			if (file[offset + i] != signature[i]) {
				return false;
			}
		}
		return true;
	}

	private static byte[] ascii(String text) {
		return text.getBytes(StandardCharsets.US_ASCII);
	}

}
