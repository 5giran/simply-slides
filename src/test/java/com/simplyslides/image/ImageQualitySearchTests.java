package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Random;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import com.simplyslides.image.ImageProperties.QualitySearch;
import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.webp.WebpWriter;

/**
 * Issue #20 완료 조건: 이미지별 WebP 품질 탐색 (docs/acceptance.md 3절 "품질 탐색"). 저장소와 DB 없이 변환기만 확인한다.
 * 가로 480인 이미지를 쓴다. 변환기가 크기를 줄이지 않으므로 테스트가 같은 픽셀로 품질별 결과를 직접 만들어 견줄 수 있다.
 * cwebp는 같은 입력과 같은 품질에 같은 바이트를 낸다. 그래서 "어느 품질을 골랐나"를 바이트가 같은지로 확인한다.
 */
class ImageQualitySearchTests {

	static final int MIN_QUALITY = 60;

	static final int MAX_QUALITY = 90;

	static final int STEP = 5;

	static byte[] png;

	static BufferedImage reference;

	@BeforeAll
	static void 잔무늬가_있는_이미지를_만든다() throws IOException {
		// 부드러운 바탕에 잔무늬를 얹는다. 잔무늬는 압축하기 어려워서 품질을 올릴수록 SSIM이 뚜렷하게 오른다. 씨앗이 고정이라 매번 같은 이미지다.
		Random random = new Random(20);
		BufferedImage image = new BufferedImage(480, 360, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < 360; y++) {
			for (int x = 0; x < 480; x++) {
				int red = clamp(x / 2 + random.nextInt(61) - 30);
				int green = clamp(y / 2 + 40 + random.nextInt(61) - 30);
				int blue = clamp((x + y) / 4 + random.nextInt(61) - 30);
				image.setRGB(x, y, red << 16 | green << 8 | blue);
			}
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, "png", out);
		png = out.toByteArray();
		reference = ImageIO.read(new ByteArrayInputStream(png));
	}

	@Test
	void 탐색을_켜면_기준을_넘는_가장_낮은_품질로_변환한다() throws IOException {
		// 기준을 "품질 75의 SSIM"으로 잡으면 답은 75다: 75는 넘고 한 단계 아래인 70은 못 넘는다.
		double ssimAt75 = ssim(webp(75));
		assertThat(ssim(webp(70))).isLessThan(ssimAt75);

		byte[] converted = converter(search(ssimAt75)).convert(png).variants().get(480);

		assertThat(converted).isEqualTo(webp(75));
	}

	@Test
	void 가장_높은_품질도_기준을_못_넘으면_가장_높은_품질로_변환하고_실패시키지_않는다() throws IOException {
		assertThat(ssim(webp(MAX_QUALITY))).isLessThan(0.9999);

		byte[] converted = converter(search(0.9999)).convert(png).variants().get(480);

		assertThat(converted).isEqualTo(webp(MAX_QUALITY));
	}

	@Test
	void 가장_낮은_품질이_기준을_넘으면_더_낮추지_않는다() throws IOException {
		byte[] converted = converter(search(0.1)).convert(png).variants().get(480);

		assertThat(converted).isEqualTo(webp(MIN_QUALITY));
	}

	@Test
	void 탐색을_끄면_고정_품질로_변환한다() throws IOException {
		QualitySearch off = new QualitySearch(false, 0.98, MIN_QUALITY, MAX_QUALITY, STEP);

		byte[] converted = converter(off).convert(png).variants().get(480);

		assertThat(converted).isEqualTo(webp(80));
	}

	// SSIM의 창(11x11)이 들어가지 않는 이미지는 견줄 수 없다.
	@Test
	void 너무_작아서_견줄_수_없는_이미지는_고정_품질로_변환한다() throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(reference.getSubimage(0, 0, 8, 8), "png", out);
		byte[] tiny = out.toByteArray();

		byte[] converted = converter(search(0.98)).convert(tiny).variants().get(8);

		assertThat(converted).isEqualTo(ImmutableImage.loader().fromBytes(tiny).bytes(WebpWriter.DEFAULT.withQ(80)));
	}

	// 처리 시간 상한을 넘으면 처리 스레드가 인터럽트된다(ImageProcessor). 탐색은 cwebp·dwebp를 실행할 때마다 이것을 본다.
	@Test
	void 처리가_중단되면_탐색을_이어_가지_않는다() {
		Thread.currentThread().interrupt();
		try {
			assertThatThrownBy(() -> converter(search(0.98)).convert(png)).isInstanceOf(IllegalStateException.class);
		}
		finally {
			// 다음 테스트로 인터럽트 표시가 넘어가지 않게 지운다.
			Thread.interrupted();
		}
	}

	@Test
	void 탐색_범위가_잘못된_설정으로는_시작하지_않는다() {
		assertThatThrownBy(() -> converter(new QualitySearch(true, 0.98, 90, 60, 5)))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> converter(new QualitySearch(true, 0.98, 60, 90, 0)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	private static QualitySearch search(double minSsim) {
		return new QualitySearch(true, minSsim, MIN_QUALITY, MAX_QUALITY, STEP);
	}

	private static ImageConverter converter(QualitySearch qualitySearch) {
		return new ImageConverter(new ImageProperties("http://localhost", DataSize.ofMegabytes(20), 300,
				Duration.ofMinutes(5), 80, qualitySearch, 50_000_000, DataSize.ofMegabytes(64), Duration.ofHours(1),
				new ImageProperties.Processing(2, 50, Duration.ofSeconds(30), Duration.ofSeconds(5)),
				new ImageProperties.Cleanup(Duration.ofHours(1), Duration.ofMinutes(10), 500)));
	}

	private static byte[] webp(int quality) throws IOException {
		return ImmutableImage.wrapAwt(reference).bytes(WebpWriter.DEFAULT.withQ(quality));
	}

	private static double ssim(byte[] webp) throws IOException {
		return Ssim.of(reference, ImmutableImage.loader().fromBytes(webp).awt());
	}

	private static int clamp(int value) {
		return Math.max(0, Math.min(255, value));
	}

}
