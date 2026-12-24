package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import com.simplyslides.image.ImageConverter.Converted;
import com.simplyslides.support.TestImages;
import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.webp.WebpWriter;

/**
 * 디코딩 예산: 큰 원본은 건너뛰며 읽어서 메모리에 올리는 픽셀 수를 묶는다. 저장소와 DB 없이 변환기만 확인한다.
 * 큰 파일을 만들지 않으려고 예산을 운영 값(64MB)보다 훨씬 작게 잡는다.
 */
class ImageConverterTests {

	@Test
	void 예산을_넘는_JPEG은_줄여서_읽지만_원본_가로세로와_크기별_결과는_그대로다() throws IOException {
		// 2000x1500(300만 픽셀)은 픽셀당 4바이트로 12MB다. 예산 4MB면 가로세로 2칸마다 한 픽셀(1000x750)로 읽는다.
		ImageConverter converter = converterWithBudget(DataSize.ofMegabytes(4));

		Converted converted = converter.convert(TestImages.jpeg(2000, 1500));

		assertThat(converted.width()).isEqualTo(2000);
		assertThat(converted.height()).isEqualTo(1500);
		assertThat(converted.variants().keySet()).containsExactly(480, 1080, 1920);
		ImmutableImage variant = ImmutableImage.loader().fromBytes(converted.variants().get(1080));
		assertThat(variant.width).isEqualTo(1080);
		assertThat(variant.height).isEqualTo(810);
	}

	@Test
	void 예산_안의_이미지는_건너뛰지_않고_읽는다() throws IOException {
		ImageConverter converter = converterWithBudget(DataSize.ofMegabytes(64));

		Converted converted = converter.convert(TestImages.png(1200, 900));

		assertThat(converted.width()).isEqualTo(1200);
		assertThat(converted.variants().keySet()).containsExactly(480, 1080);
	}

	// WebP는 외부 프로세스(dwebp)가 통째로 풀어서 넘겨주므로 줄여서 읽을 수 없다. 예산을 넘으면 풀지 않는다.
	@Test
	void 예산을_넘는_WebP는_풀지_않고_PIXEL_LIMIT_EXCEEDED로_거부한다() throws IOException {
		byte[] webp = ImmutableImage.loader().fromBytes(TestImages.png(1200, 900)).bytes(WebpWriter.DEFAULT.withQ(80));

		// 1200x900 x 12바이트 = 약 13MB
		assertThat(converterWithBudget(DataSize.ofMegabytes(16)).convert(webp).width()).isEqualTo(1200);
		assertThatThrownBy(() -> converterWithBudget(DataSize.ofMegabytes(8)).convert(webp))
			.isInstanceOfSatisfying(ImageRejectedException.class,
					rejected -> assertThat(rejected.reason()).isEqualTo(ImageFailureReason.PIXEL_LIMIT_EXCEEDED));
	}

	// 휴대폰을 세로로 들고 찍은 사진은 픽셀은 가로로 저장하고 "90도 돌려서 보라"는 표시(EXIF)만 붙인다.
	@Test
	void 회전_정보가_있는_JPEG은_눈에_보이는_방향으로_세운다() throws IOException {
		byte[] landscape = TestImages.jpeg(800, 600);
		byte[] rotated = withExifOrientation(landscape, 6);

		Converted converted = converterWithBudget(DataSize.ofMegabytes(64)).convert(rotated);

		assertThat(converted.width()).isEqualTo(600);
		assertThat(converted.height()).isEqualTo(800);
		ImmutableImage variant = ImmutableImage.loader().fromBytes(converted.variants().get(480));
		assertThat(variant.width).isEqualTo(480);
		assertThat(variant.height).isEqualTo(640);
	}

	private static ImageConverter converterWithBudget(DataSize decodeBudget) {
		return new ImageConverter(new ImageProperties("http://localhost", DataSize.ofMegabytes(20), 300,
				Duration.ofMinutes(5), 80, new ImageProperties.QualitySearch(false, 0.98, 60, 90, 5), 50_000_000,
				decodeBudget, Duration.ofHours(1),
				new ImageProperties.Processing(2, 50, Duration.ofSeconds(30), Duration.ofSeconds(5)),
				new ImageProperties.Cleanup(Duration.ofHours(1), Duration.ofMinutes(10), 500)));
	}

	// JPEG 시작 표시(FF D8) 바로 뒤에 "방향" 값 하나만 든 EXIF 조각을 끼워 넣는다.
	private static byte[] withExifOrientation(byte[] jpeg, int orientation) {
		byte[] exif = { (byte) 0xFF, (byte) 0xE1, 0x00, 0x22, 'E', 'x', 'i', 'f', 0, 0,
				// TIFF 헤더: 빅 엔디언, 첫 목록은 8바이트 뒤
				'M', 'M', 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08,
				// 항목 1개: 태그 0x0112(방향), 형식 3(SHORT), 개수 1, 값
				0x00, 0x01, 0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, 0x00, (byte) orientation, 0x00, 0x00,
				// 다음 목록 없음
				0x00, 0x00, 0x00, 0x00 };
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.write(jpeg, 0, 2);
		out.writeBytes(exif);
		out.write(jpeg, 2, jpeg.length - 2);
		return out.toByteArray();
	}

}
