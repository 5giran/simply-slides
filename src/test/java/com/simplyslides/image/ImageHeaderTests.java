package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.management.ManagementFactory;

import org.junit.jupiter.api.Test;

import com.simplyslides.image.ImageHeader.Size;
import com.simplyslides.support.TestImages;
import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.webp.WebpWriter;

/**
 * 픽셀 수 검사는 디코딩 전에 헤더만 읽어서 한다 (docs/acceptance.md 3절 "처리").
 */
class ImageHeaderTests {

	static final long MB = 1024 * 1024;

	@Test
	void 픽셀_수_검사는_헤더만_읽는다_20000x20000_PNG를_검사하는_동안_힙을_10MB_넘게_쓰지_않는다() throws IOException {
		byte[] bomb = TestImages.hugePng(20000, 20000);
		// 파일은 작다. 풀면 4억 픽셀이다.
		assertThat(bomb.length).isLessThan((int) MB);
		// 이 스레드가 지금까지 힙에 잡은 바이트 수(JVM이 스레드별로 센다). GC나 다른 스레드의 영향을 받지 않는다.
		var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
		long before = threads.getCurrentThreadAllocatedBytes();

		Size size = ImageHeader.read(ImageFormat.PNG, bomb);

		long allocated = threads.getCurrentThreadAllocatedBytes() - before;
		assertThat(size).isEqualTo(new Size(20000, 20000));
		assertThat(size.pixels()).isEqualTo(400_000_000L);
		assertThat(allocated).isLessThan(10 * MB);
	}

	@Test
	void JPEG과_PNG의_가로세로를_헤더에서_읽는다() throws IOException {
		assertThat(ImageHeader.read(ImageFormat.JPEG, TestImages.jpeg(640, 480))).isEqualTo(new Size(640, 480));
		assertThat(ImageHeader.read(ImageFormat.PNG, TestImages.png(300, 200))).isEqualTo(new Size(300, 200));
	}

	// WebP는 저장 방식이 세 가지이고 가로세로가 적힌 자리가 서로 다르다.
	@Test
	void WebP의_가로세로를_저장_방식별로_읽는다() throws IOException {
		ImmutableImage opaque = ImmutableImage.loader().fromBytes(TestImages.png(300, 200));
		// 반투명 픽셀이 있으면 손실 WebP가 확장 방식(VP8X + 알파)으로 저장된다.
		ImmutableImage translucent = ImmutableImage.filled(300, 200, new java.awt.Color(200, 80, 40, 128));

		byte[] lossy = opaque.bytes(WebpWriter.DEFAULT.withQ(80));
		byte[] lossless = opaque.bytes(WebpWriter.DEFAULT.withLossless());
		byte[] extended = translucent.bytes(WebpWriter.DEFAULT.withQ(80));

		assertThat(chunk(lossy)).isEqualTo("VP8 ");
		assertThat(chunk(lossless)).isEqualTo("VP8L");
		assertThat(chunk(extended)).isEqualTo("VP8X");
		for (byte[] webp : new byte[][] { lossy, lossless, extended }) {
			assertThat(ImageFormat.detect(webp)).hasValue(ImageFormat.WEBP);
			assertThat(ImageHeader.read(ImageFormat.WEBP, webp)).isEqualTo(new Size(300, 200));
		}
	}

	private static String chunk(byte[] webp) {
		return new String(webp, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
	}

}
