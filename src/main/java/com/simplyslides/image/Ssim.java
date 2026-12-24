package com.simplyslides.image;

import java.awt.image.BufferedImage;

/**
 * 두 이미지가 얼마나 같아 보이는지를 0~1로 낸다(SSIM, 1이면 같다). 압축한 결과를 압축 전과 견줄 때 쓴다.
 * 정의는 Wang 외(2004) 그대로다: 11x11 가우시안 창(σ 1.5)을 한 칸씩 옮기며 밝기·대비·구조가 같은 정도를 계산해 평균한다.
 * R·G·B 채널마다 계산해 평균한다. 밝기만 보면 손실 WebP가 색을 뭉개는 것(얇은 색 선, 작은 색 글자)을 놓친다.
 * 라이브러리를 더하지 않고 직접 짰다. 값이 맞는지는 SsimTests가 다른 구현의 값과 견준다.
 */
final class Ssim {

	static final int WINDOW = 11;

	private static final float[] GAUSSIAN = gaussian(WINDOW, 1.5);

	// 분모가 0에 가까울 때 값이 튀지 않게 하는 상수(K1 0.01, K2 0.03, 값의 범위 255)
	private static final double C1 = Math.pow(0.01 * 255, 2);

	private static final double C2 = Math.pow(0.03 * 255, 2);

	private static final int CHANNELS = 3;

	private Ssim() {
	}

	/** 창(11x11)이 들어갈 만큼 큰 이미지인가. 아니면 계산할 수 없다. */
	static boolean fits(BufferedImage image) {
		return image.getWidth() >= WINDOW && image.getHeight() >= WINDOW;
	}

	/**
	 * 이미지를 줄이지 않고 그 해상도 그대로, 창이 이미지 안에 다 들어가는 자리에서만 계산한다. 투명도가 있으면 흰 바탕에 올린 색으로 견준다.
	 * 메모리: 가로로 거른 줄을 창의 높이(11줄)만큼만 들고 있는다. 이미지 전체를 실수 배열로 풀지 않으므로
	 * 가로 1920에서도 약 1.3MB다(3채널 x 값 5종 x 11줄 x 1910칸 x 4바이트).
	 */
	static double of(BufferedImage a, BufferedImage b) {
		int width = a.getWidth();
		int height = a.getHeight();
		if (b.getWidth() != width || b.getHeight() != height) {
			throw new IllegalArgumentException(
					"크기가 다르다: %dx%d, %dx%d".formatted(width, height, b.getWidth(), b.getHeight()));
		}
		if (!fits(a)) {
			throw new IllegalArgumentException("창(11x11)보다 작은 이미지: %dx%d".formatted(width, height));
		}
		int outWidth = width - WINDOW + 1;
		// [채널][값 5종: x 평균, y 평균, x², y², xy][줄][칸]
		float[][][][] ring = new float[CHANNELS][5][WINDOW][outWidth];
		int[] rowA = new int[width];
		int[] rowB = new int[width];
		float[][] x = new float[CHANNELS][width];
		float[][] y = new float[CHANNELS][width];
		boolean alphaA = a.getColorModel().hasAlpha();
		boolean alphaB = b.getColorModel().hasAlpha();
		double sum = 0;
		for (int row = 0; row < height; row++) {
			a.getRGB(0, row, width, 1, rowA, 0, width);
			b.getRGB(0, row, width, 1, rowB, 0, width);
			split(rowA, alphaA, x);
			split(rowB, alphaB, y);
			int slot = row % WINDOW;
			for (int c = 0; c < CHANNELS; c++) {
				filterRow(x[c], y[c], ring[c], slot, outWidth);
			}
			if (row < WINDOW - 1) {
				continue;
			}
			// 가우시안은 위아래가 대칭이라 "가장 오래된 줄부터" 순서만 맞추면 된다.
			int oldest = (row + 1) % WINDOW;
			for (int c = 0; c < CHANNELS; c++) {
				sum += windowsEndingAt(ring[c], oldest, outWidth);
			}
		}
		double positions = (double) outWidth * (height - WINDOW + 1);
		return sum / CHANNELS / positions;
	}

	// 한 줄을 가로로 거른다(가우시안 가중 평균). 세로는 11줄이 모였을 때 한다.
	private static void filterRow(float[] xs, float[] ys, float[][][] values, int slot, int outWidth) {
		for (int col = 0; col < outWidth; col++) {
			float mx = 0;
			float my = 0;
			float xx = 0;
			float yy = 0;
			float xy = 0;
			for (int k = 0; k < WINDOW; k++) {
				float w = GAUSSIAN[k];
				float xv = xs[col + k];
				float yv = ys[col + k];
				mx += w * xv;
				my += w * yv;
				xx += w * xv * xv;
				yy += w * yv * yv;
				xy += w * xv * yv;
			}
			values[0][slot][col] = mx;
			values[1][slot][col] = my;
			values[2][slot][col] = xx;
			values[3][slot][col] = yy;
			values[4][slot][col] = xy;
		}
	}

	// 가장 최근 11줄을 세로로 걸러, 그 줄에서 끝나는 창들의 SSIM을 더한다.
	private static double windowsEndingAt(float[][][] values, int oldest, int outWidth) {
		double sum = 0;
		for (int col = 0; col < outWidth; col++) {
			double mx = 0;
			double my = 0;
			double xx = 0;
			double yy = 0;
			double xy = 0;
			for (int k = 0; k < WINDOW; k++) {
				int line = (oldest + k) % WINDOW;
				float w = GAUSSIAN[k];
				mx += w * values[0][line][col];
				my += w * values[1][line][col];
				xx += w * values[2][line][col];
				yy += w * values[3][line][col];
				xy += w * values[4][line][col];
			}
			double varianceX = xx - mx * mx;
			double varianceY = yy - my * my;
			double covariance = xy - mx * my;
			sum += ((2 * mx * my + C1) * (2 * covariance + C2))
					/ ((mx * mx + my * my + C1) * (varianceX + varianceY + C2));
		}
		return sum;
	}

	// 한 줄의 ARGB → R, G, B 세 줄. 투명도가 있으면 흰 바탕에 올린다.
	private static void split(int[] argb, boolean hasAlpha, float[][] out) {
		for (int i = 0; i < argb.length; i++) {
			int pixel = argb[i];
			float red = (pixel >> 16) & 0xFF;
			float green = (pixel >> 8) & 0xFF;
			float blue = pixel & 0xFF;
			if (hasAlpha) {
				float alpha = ((pixel >>> 24) & 0xFF) / 255f;
				red = red * alpha + 255 * (1 - alpha);
				green = green * alpha + 255 * (1 - alpha);
				blue = blue * alpha + 255 * (1 - alpha);
			}
			out[0][i] = red;
			out[1][i] = green;
			out[2][i] = blue;
		}
	}

	private static float[] gaussian(int size, double sigma) {
		double[] weights = new double[size];
		double total = 0;
		for (int i = 0; i < size; i++) {
			double distance = i - (size - 1) / 2.0;
			weights[i] = Math.exp(-distance * distance / (2 * sigma * sigma));
			total += weights[i];
		}
		float[] normalized = new float[size];
		for (int i = 0; i < size; i++) {
			normalized[i] = (float) (weights[i] / total);
		}
		return normalized;
	}

}
