package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.awt.image.BufferedImage;
import java.util.function.IntUnaryOperator;

import org.junit.jupiter.api.Test;

/**
 * SSIM 계산을 라이브러리 없이 직접 짰으므로 값이 맞는지 여기서 확인한다.
 */
class SsimTests {

	@Test
	void 같은_이미지는_1이다() {
		BufferedImage image = pattern(64, 48, BufferedImage.TYPE_INT_RGB);

		assertThat(Ssim.of(image, image)).isEqualTo(1.0, within(1e-9));
	}

	// 기대 값은 같은 정의를 numpy로 따로 짜서 구했다(11x11 가우시안 σ 1.5, K1 0.01, K2 0.03, R·G·B 채널별 평균).
	@Test
	void 다른_구현으로_구한_값과_같다() {
		BufferedImage original = pattern(64, 48, BufferedImage.TYPE_INT_RGB);
		// 채널 값을 32단계로 뭉갠다
		BufferedImage coarse = map(original, value -> value / 32 * 32 + 16);

		assertThat(Ssim.of(original, coarse)).isEqualTo(0.811905, within(1e-5));
	}

	@Test
	void 더_많이_뭉갠_이미지가_더_낮다() {
		BufferedImage original = pattern(64, 48, BufferedImage.TYPE_INT_RGB);

		double slightly = Ssim.of(original, map(original, value -> value / 8 * 8 + 4));
		double heavily = Ssim.of(original, map(original, value -> value / 64 * 64 + 32));

		assertThat(slightly).isLessThan(1.0);
		assertThat(heavily).isLessThan(slightly);
	}

	// 손실 WebP는 투명도를 따로 저장한다. 투명한 곳의 색 값이 달라져도 눈에는 같으므로 흰 바탕에 올려서 견준다.
	@Test
	void 투명한_곳은_흰_바탕에_올린_색으로_본다() {
		BufferedImage transparent = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
		BufferedImage white = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < 32; y++) {
			for (int x = 0; x < 32; x++) {
				// 완전히 투명한 검정
				transparent.setRGB(x, y, 0x00000000);
				white.setRGB(x, y, 0xFFFFFF);
			}
		}

		assertThat(Ssim.of(transparent, white)).isEqualTo(1.0, within(1e-9));
	}

	@Test
	void 크기가_다르거나_창보다_작으면_계산하지_않는다() {
		BufferedImage image = pattern(64, 48, BufferedImage.TYPE_INT_RGB);

		assertThatThrownBy(() -> Ssim.of(image, pattern(48, 64, BufferedImage.TYPE_INT_RGB)))
			.isInstanceOf(IllegalArgumentException.class);
		BufferedImage tiny = pattern(10, 48, BufferedImage.TYPE_INT_RGB);
		assertThat(Ssim.fits(tiny)).isFalse();
		assertThatThrownBy(() -> Ssim.of(tiny, tiny)).isInstanceOf(IllegalArgumentException.class);
	}

	// 줄무늬가 겹친 무늬. 식이 정해져 있어서 다른 구현에서도 같은 이미지를 만들 수 있다.
	private static BufferedImage pattern(int width, int height, int type) {
		BufferedImage image = new BufferedImage(width, height, type);
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int red = (x * 7 + y * 13) % 256;
				int green = (x * 3 + y * 5) % 256;
				int blue = (x + y * 2) % 256;
				image.setRGB(x, y, 0xFF000000 | red << 16 | green << 8 | blue);
			}
		}
		return image;
	}

	private static BufferedImage map(BufferedImage source, IntUnaryOperator channel) {
		BufferedImage mapped = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < source.getHeight(); y++) {
			for (int x = 0; x < source.getWidth(); x++) {
				int rgb = source.getRGB(x, y);
				int red = channel.applyAsInt((rgb >> 16) & 0xFF);
				int green = channel.applyAsInt((rgb >> 8) & 0xFF);
				int blue = channel.applyAsInt(rgb & 0xFF);
				mapped.setRGB(x, y, 0xFF000000 | red << 16 | green << 8 | blue);
			}
		}
		return mapped;
	}

}
