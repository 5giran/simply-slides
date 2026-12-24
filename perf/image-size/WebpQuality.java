import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.stream.Stream;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.metadata.ImageMetadata;
import com.sksamuel.scrimage.metadata.OrientationTools;
import com.sksamuel.scrimage.webp.WebpWriter;

/**
 * 성능 측정 계획 1번: WebP 품질별 용량, SSIM, 변환 시간 (perf/image-size/README.md).
 *
 * 표본마다 서버와 같은 순서로 기준 이미지를 만든다(디코딩 → 회전 정보 반영 → 가로 크기로 줄이기).
 * 그 기준 이미지를 품질별 손실 WebP로 바꾸고, 다시 풀어서 기준 이미지와 SSIM을 잰다.
 * 변환은 앱과 같은 라이브러리(scrimage가 실행하는 cwebp)로 한다. 그래서 앱의 실행 클래스패스로 돌린다.
 *
 *   java -cp "$(./gradlew -q -I perf/image-size/classpath.init.gradle printRuntimeClasspath)" \
 *     perf/image-size/WebpQuality.java <표본 폴더> [--qualities 75,80,85,90] [--widths 1080] [--runs 3] [--json 결과.json]
 *
 * 두 파일의 SSIM만 계산할 수도 있다: ... perf/image-size/WebpQuality.java --compare a.png b.png
 */
public class WebpQuality {

	// 서버의 디코딩 예산(app.image.decode-budget)과 픽셀당 어림값(ImageConverter). 예산을 넘는 원본은 서버처럼 건너뛰며 읽는다.
	static final long DECODE_BUDGET_BYTES = 64L * 1024 * 1024;
	static final int BYTES_PER_OPAQUE_PIXEL = 4;
	static final int BYTES_PER_OTHER_PIXEL = 12;

	record Row(String name, String group, int width, int quality, int bytes, double ssim, double ssimLuma,
			double encodeMs, double decodeMs, double ssimMs) {
	}

	public static void main(String[] args) throws Exception {
		if (args[0].equals("--compare")) {
			// 두 파일의 SSIM만 계산한다. 다른 구현의 값과 맞춰 볼 때 쓴다.
			double[] ssim = ssim(ImageIO.read(Path.of(args[1]).toFile()), ImageIO.read(Path.of(args[2]).toFile()));
			System.out.printf("RGB 평균 %.6f, 밝기만 %.6f%n", ssim[0], ssim[1]);
			return;
		}
		Path folder = Path.of(args[0]);
		int[] qualities = { 75, 80, 85, 90 };
		int[] widths = { 1080 };
		int runs = 3;
		Path json = null;
		for (int i = 1; i < args.length; i += 2) {
			switch (args[i]) {
				case "--qualities" -> qualities = ints(args[i + 1]);
				case "--widths" -> widths = ints(args[i + 1]);
				case "--runs" -> runs = Integer.parseInt(args[i + 1]);
				case "--json" -> json = Path.of(args[i + 1]);
				default -> throw new IllegalArgumentException(args[i]);
			}
		}
		ImageIO.setUseCache(false);
		List<Path> files;
		try (Stream<Path> list = Files.list(folder)) {
			files = list.filter(p -> p.toString().matches("(?i).*\\.(jpe?g|png)")).sorted().toList();
		}
		if (files.isEmpty()) {
			throw new IllegalArgumentException(folder + "에 사진(jpg, png)이 없다");
		}

		// 예열: 첫 표본으로 한 번 돈다(cwebp·dwebp를 임시 폴더에 푸는 일, JIT). 수치에는 넣지 않는다.
		ImmutableImage warm = decode(Files.readAllBytes(files.get(0))).scaleToWidth(480);
		ssim(warm.awt(), decodeWebp(warm.bytes(WebpWriter.DEFAULT.withQ(80))));

		List<Row> rows = new ArrayList<>();
		for (Path file : files) {
			String name = file.getFileName().toString();
			// 이 표본에서는 사진이 모두 JPEG이고 스크린샷·표·그래프가 모두 PNG다.
			String group = name.toLowerCase(Locale.ROOT).endsWith(".png") ? "screen" : "photo";
			ImmutableImage image = decode(Files.readAllBytes(file));
			for (int width : widths) {
				if (image.width < width) {
					continue; // 서버는 원본보다 큰 크기를 만들지 않는다
				}
				ImmutableImage reference = width == image.width ? image : image.scaleToWidth(width);
				for (int quality : qualities) {
					WebpWriter writer = WebpWriter.DEFAULT.withQ(quality);
					double[] times = new double[runs];
					byte[] webp = null;
					for (int run = 0; run < runs; run++) {
						long started = System.nanoTime();
						webp = reference.bytes(writer);
						times[run] = (System.nanoTime() - started) / 1e6;
					}
					Arrays.sort(times);
					// 품질 탐색이 한 번 해 볼 때마다 더 드는 일: 다시 풀기와 SSIM 계산. 한 번씩만 잰다.
					long started = System.nanoTime();
					BufferedImage decoded = decodeWebp(webp);
					double decodeMs = (System.nanoTime() - started) / 1e6;
					started = System.nanoTime();
					double[] ssim = ssim(reference.awt(), decoded);
					double ssimMs = (System.nanoTime() - started) / 1e6;
					rows.add(new Row(name, group, width, quality, webp.length, ssim[0], ssim[1], times[runs / 2],
							decodeMs, ssimMs));
				}
			}
			System.err.println("끝: " + name);
		}
		if (json != null) {
			Files.writeString(json, toJson(rows), StandardCharsets.UTF_8);
		}
		report(rows, widths, qualities);
	}

	// ---- 서버(ImageConverter)와 같은 디코딩 ----

	static ImmutableImage decode(byte[] original) throws IOException {
		boolean jpeg = (original[0] & 0xFF) == 0xFF && (original[1] & 0xFF) == 0xD8;
		ImageReader reader = ImageIO.getImageReadersByFormatName(jpeg ? "jpeg" : "png").next();
		BufferedImage decoded;
		try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(original))) {
			reader.setInput(input, true, true);
			long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
			int decodedType = reader.getImageTypes(0).next().getBufferedImageType();
			int bytesPerPixel = decodedType == BufferedImage.TYPE_3BYTE_BGR ? BYTES_PER_OPAQUE_PIXEL
					: BYTES_PER_OTHER_PIXEL;
			int step = 1;
			while (pixels / ((long) step * step) * bytesPerPixel > DECODE_BUDGET_BYTES) {
				step++;
			}
			ImageReadParam param = reader.getDefaultReadParam();
			param.setSourceSubsampling(step, step, 0, 0);
			decoded = reader.read(0, param);
		}
		finally {
			reader.dispose();
		}
		ImmutableImage image = ImmutableImage.wrapAwt(toScalableType(decoded));
		return jpeg ? OrientationTools.reorient(image, ImageMetadata.fromBytes(original)) : image;
	}

	static BufferedImage toScalableType(BufferedImage decoded) {
		int type = decoded.getType();
		if (type == BufferedImage.TYPE_3BYTE_BGR || type == BufferedImage.TYPE_4BYTE_ABGR
				|| type == BufferedImage.TYPE_INT_RGB || type == BufferedImage.TYPE_INT_ARGB) {
			return decoded;
		}
		BufferedImage converted = new BufferedImage(decoded.getWidth(), decoded.getHeight(),
				decoded.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = converted.createGraphics();
		graphics.drawImage(decoded, 0, 0, null);
		graphics.dispose();
		return converted;
	}

	static BufferedImage decodeWebp(byte[] webp) throws IOException {
		return ImmutableImage.loader().detectOrientation(false).detectMetadata(false).fromBytes(webp).awt();
	}

	// ---- SSIM ----

	static final int WINDOW = 11;
	static final float[] GAUSSIAN = gaussian(WINDOW, 1.5);
	static final double C1 = Math.pow(0.01 * 255, 2);
	static final double C2 = Math.pow(0.03 * 255, 2);

	/**
	 * 두 이미지의 SSIM(Wang 외, 2004). 창은 11x11 가우시안(σ 1.5), 상수는 K1 0.01, K2 0.03, 값의 범위 255다.
	 * 이미지를 줄이지 않고 그 해상도 그대로, 창이 이미지 안에 다 들어가는 자리에서만 계산해 평균한다.
	 * 투명도가 있으면 흰 바탕에 올린 색으로 견준다.
	 *
	 * @return [R·G·B 채널별 SSIM의 평균, 밝기(BT.601 Y)만의 SSIM]
	 */
	static double[] ssim(BufferedImage a, BufferedImage b) {
		int width = a.getWidth();
		int height = a.getHeight();
		if (b.getWidth() != width || b.getHeight() != height) {
			throw new IllegalArgumentException("크기가 다르다");
		}
		if (width < WINDOW || height < WINDOW) {
			throw new IllegalArgumentException("창(11x11)보다 작은 이미지");
		}
		int channels = 4; // R, G, B, Y
		int outWidth = width - WINDOW + 1;
		// 가로로 거른 줄을 창의 높이(11줄)만큼만 들고 있는다. 이미지 전체를 실수 배열로 풀지 않는다.
		// [채널][값 5종: x, y, xx, yy, xy][줄][칸]
		float[][][][] ring = new float[channels][5][WINDOW][outWidth];
		int[] rowA = new int[width];
		int[] rowB = new int[width];
		float[][] x = new float[channels][width];
		float[][] y = new float[channels][width];
		boolean alphaA = a.getColorModel().hasAlpha();
		boolean alphaB = b.getColorModel().hasAlpha();
		double[] sum = new double[channels];
		for (int row = 0; row < height; row++) {
			a.getRGB(0, row, width, 1, rowA, 0, width);
			b.getRGB(0, row, width, 1, rowB, 0, width);
			split(rowA, alphaA, x);
			split(rowB, alphaB, y);
			int slot = row % WINDOW;
			for (int c = 0; c < channels; c++) {
				float[] xs = x[c];
				float[] ys = y[c];
				float[][][] values = ring[c];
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
			if (row < WINDOW - 1) {
				continue;
			}
			// 가우시안은 위아래가 대칭이라 줄의 순서와 무관하게 "가장 오래된 줄부터"만 맞추면 된다.
			int oldest = (row + 1) % WINDOW;
			for (int c = 0; c < channels; c++) {
				float[][][] values = ring[c];
				double channelSum = 0;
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
					double varX = xx - mx * mx;
					double varY = yy - my * my;
					double cov = xy - mx * my;
					channelSum += ((2 * mx * my + C1) * (2 * cov + C2)) / ((mx * mx + my * my + C1) * (varX + varY + C2));
				}
				sum[c] += channelSum;
			}
		}
		double positions = (double) outWidth * (height - WINDOW + 1);
		return new double[] { (sum[0] + sum[1] + sum[2]) / 3 / positions, sum[3] / positions };
	}

	// 한 줄의 ARGB → R, G, B, Y 네 줄. 투명도가 있으면 흰 바탕에 올린다.
	static void split(int[] argb, boolean hasAlpha, float[][] out) {
		for (int i = 0; i < argb.length; i++) {
			int pixel = argb[i];
			float r = (pixel >> 16) & 0xFF;
			float g = (pixel >> 8) & 0xFF;
			float b = pixel & 0xFF;
			if (hasAlpha) {
				float alpha = ((pixel >>> 24) & 0xFF) / 255f;
				r = r * alpha + 255 * (1 - alpha);
				g = g * alpha + 255 * (1 - alpha);
				b = b * alpha + 255 * (1 - alpha);
			}
			out[0][i] = r;
			out[1][i] = g;
			out[2][i] = b;
			out[3][i] = 0.299f * r + 0.587f * g + 0.114f * b;
		}
	}

	static float[] gaussian(int size, double sigma) {
		double[] weights = new double[size];
		double total = 0;
		for (int i = 0; i < size; i++) {
			double d = i - (size - 1) / 2.0;
			weights[i] = Math.exp(-d * d / (2 * sigma * sigma));
			total += weights[i];
		}
		float[] normalized = new float[size];
		for (int i = 0; i < size; i++) {
			normalized[i] = (float) (weights[i] / total);
		}
		return normalized;
	}

	// ---- 출력 ----

	static void report(List<Row> rows, int[] widths, int[] qualities) {
		for (int width : widths) {
			List<Row> ofWidth = rows.stream().filter(r -> r.width() == width).toList();
			long samples = ofWidth.stream().map(Row::name).distinct().count();
			System.out.printf("%n가로 %d (%d장)%n%n", width, samples);
			System.out.println("| 품질 | 평균 용량 | 사진 | 화면 | SSIM 최소 | SSIM 평균 | 사진 최소 / 평균 | 화면 최소 / 평균 | 0.98 미만 (사진 / 화면) | 밝기만 최소 | 변환 시간 평균 |");
			System.out.println("|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|");
			for (int quality : qualities) {
				List<Row> q = ofWidth.stream().filter(r -> r.quality() == quality).toList();
				List<Row> photos = q.stream().filter(r -> r.group().equals("photo")).toList();
				List<Row> screens = q.stream().filter(r -> r.group().equals("screen")).toList();
				Predicate<Row> below = r -> r.ssim() < 0.98;
				System.out.printf("| %d | %s | %s | %s | %.4f | %.4f | %.4f / %.4f | %.4f / %.4f | %d (%d / %d) | %.4f | %.0fms |%n",
						quality, kb(meanBytes(q)), kb(meanBytes(photos)), kb(meanBytes(screens)),
						q.stream().mapToDouble(Row::ssim).min().orElse(Double.NaN),
						q.stream().mapToDouble(Row::ssim).average().orElse(Double.NaN),
						photos.stream().mapToDouble(Row::ssim).min().orElse(Double.NaN),
						photos.stream().mapToDouble(Row::ssim).average().orElse(Double.NaN),
						screens.stream().mapToDouble(Row::ssim).min().orElse(Double.NaN),
						screens.stream().mapToDouble(Row::ssim).average().orElse(Double.NaN),
						q.stream().filter(below).count(), photos.stream().filter(below).count(),
						screens.stream().filter(below).count(),
						q.stream().mapToDouble(Row::ssimLuma).min().orElse(Double.NaN),
						q.stream().mapToDouble(Row::encodeMs).average().orElse(Double.NaN));
			}
			System.out.printf("%n한 번 해 보는 데 드는 시간(평균): 변환 %.0fms + 다시 풀기 %.0fms + SSIM 계산 %.0fms%n",
					ofWidth.stream().mapToDouble(Row::encodeMs).average().orElse(Double.NaN),
					ofWidth.stream().mapToDouble(Row::decodeMs).average().orElse(Double.NaN),
					ofWidth.stream().mapToDouble(Row::ssimMs).average().orElse(Double.NaN));
			System.out.printf("%n표본별 SSIM (가로 %d)%n%n", width);
			StringBuilder head = new StringBuilder("| 표본 |");
			StringBuilder rule = new StringBuilder("|---|");
			for (int quality : qualities) {
				head.append(" 품질 ").append(quality).append(" |");
				rule.append("--:|");
			}
			System.out.println(head);
			System.out.println(rule);
			for (String name : ofWidth.stream().map(Row::name).distinct().toList()) {
				StringBuilder line = new StringBuilder("| " + name + " |");
				for (int quality : qualities) {
					Row row = ofWidth.stream().filter(r -> r.name().equals(name) && r.quality() == quality)
						.findFirst().orElseThrow();
					line.append(String.format(" %.4f (%s) |", row.ssim(), kb(row.bytes())));
				}
				System.out.println(line);
			}
		}
	}

	static double meanBytes(List<Row> rows) {
		return rows.stream().mapToInt(Row::bytes).average().orElse(Double.NaN);
	}

	static String kb(double bytes) {
		return String.format("%.0fKB", bytes / 1024);
	}

	static String toJson(List<Row> rows) {
		StringBuilder json = new StringBuilder("[\n");
		for (int i = 0; i < rows.size(); i++) {
			Row r = rows.get(i);
			json.append(String.format(Locale.ROOT,
					"  {\"name\": \"%s\", \"group\": \"%s\", \"width\": %d, \"quality\": %d, \"bytes\": %d, \"ssim\": %.6f, \"ssimLuma\": %.6f, \"encodeMs\": %.1f, \"decodeMs\": %.1f, \"ssimMs\": %.1f}%s%n",
					r.name(), r.group(), r.width(), r.quality(), r.bytes(), r.ssim(), r.ssimLuma(), r.encodeMs(),
					r.decodeMs(), r.ssimMs(), i < rows.size() - 1 ? "," : ""));
		}
		return json.append("]\n").toString();
	}

	static int[] ints(String csv) {
		return Arrays.stream(csv.split(",")).mapToInt(Integer::parseInt).toArray();
	}

}
