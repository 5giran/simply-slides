package com.simplyslides.image;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.simplyslides.image.ImageProperties.QualitySearch;
import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.metadata.ImageMetadata;
import com.sksamuel.scrimage.metadata.OrientationTools;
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

	// 디코딩한 픽셀 하나가 처리 중에 차지하는 힙(바이트)의 어림값. 디코딩 결과에 변환 중 생기는 복사본을 더한 값이다.
	// 불투명 8비트 컬러(JPEG, RGB PNG)는 픽셀당 3바이트로 풀리고 복사본이 작다.
	static final int BYTES_PER_OPAQUE_PIXEL = 4;

	// 그 밖(투명도, 흑백, 팔레트, 16비트, WebP)은 int 배열로 바꾸는 복사가 한두 번 더 생긴다.
	static final int BYTES_PER_OTHER_PIXEL = 12;

	static {
		// ImageIO가 입력을 임시 파일로 복사하지 않게 한다. 파일은 이미 메모리에 있다.
		ImageIO.setUseCache(false);
	}

	private static final Logger log = LoggerFactory.getLogger(ImageConverter.class);

	private final int webpQuality;

	private final QualitySearch qualitySearch;

	private final long maxPixels;

	private final long decodeBudgetBytes;

	ImageConverter(ImageProperties properties) {
		this.webpQuality = properties.webpQuality();
		this.qualitySearch = properties.qualitySearch();
		if (qualitySearch.enabled() && (qualitySearch.step() < 1
				|| qualitySearch.minQuality() > qualitySearch.maxQuality())) {
			throw new IllegalArgumentException("app.image.quality-search의 범위가 잘못됐다: " + qualitySearch);
		}
		this.maxPixels = properties.maxPixels();
		this.decodeBudgetBytes = properties.decodeBudget().toBytes();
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
		ImmutableImage image = decode(format, original, size);
		// 회전 정보(EXIF)로 90도 돌린 사진은 가로세로가 헤더와 반대다.
		boolean rotated = image.width < image.height != size.width() < size.height();
		int width = rotated ? size.height() : size.width();
		int height = rotated ? size.width() : size.height();

		Map<Integer, byte[]> variants = new LinkedHashMap<>();
		ImmutableImage smallest = null;
		for (int variantWidth : ImageFile.variantWidths(width)) {
			ImmutableImage scaled = variantWidth == image.width ? image : image.scaleToWidth(variantWidth);
			variants.put(variantWidth, qualitySearch.enabled() && Ssim.fits(scaled.awt()) ? encodeSearchingQuality(scaled)
					: encode(scaled, webpQuality));
			if (smallest == null) {
				smallest = scaled;
			}
		}
		return new Converted(width, height, averageColor(smallest.awt()), variants);
	}

	private static ImageHeader.Size readHeader(ImageFormat format, byte[] original) {
		try {
			return ImageHeader.read(format, original);
		}
		catch (IOException | RuntimeException e) {
			throw new ImageRejectedException(ImageFailureReason.DECODE_FAILED, "헤더를 읽을 수 없다: " + e.getMessage());
		}
	}

	/**
	 * 픽셀로 푼다. 결과가 디코딩 예산(기본 64MB)을 넘지 않게 한다.
	 * 픽셀 수 상한(5,000만)만으로는 부족하다. 48MP JPEG 한 장을 통째로 풀면 144MB이고, 두 장을 동시에 풀면 힙 512MB가 모자란다(docs/performance.md 3번).
	 */
	private ImmutableImage decode(ImageFormat format, byte[] original, ImageHeader.Size size) {
		try {
			BufferedImage decoded = format == ImageFormat.WEBP ? decodeWebp(original, size)
					: decodeSkippingPixels(format, original, size);
			ImmutableImage image = ImmutableImage.wrapAwt(toScalableType(decoded));
			// 휴대폰 사진에 든 회전 정보(EXIF)를 반영해 눈에 보이는 방향으로 세운다. 브라우저가 줄여서 올린 파일에는 이 정보가 없다.
			return format == ImageFormat.JPEG ? OrientationTools.reorient(image, ImageMetadata.fromBytes(original))
					: image;
		}
		catch (IOException | RuntimeException e) {
			if (e instanceof ImageRejectedException rejected) {
				throw rejected;
			}
			throw new ImageRejectedException(ImageFailureReason.DECODE_FAILED, "이미지를 읽을 수 없다: " + e.getMessage());
		}
	}

	/**
	 * JPEG·PNG: 예산을 넘는 원본은 가로세로 n칸마다 한 픽셀만 읽는다(subsampling). 디코더가 한 줄씩 풀면서 건너뛰므로
	 * 원본 전체가 메모리에 올라오지 않는다. 가장 큰 결과물이 가로 1920이라서 48MP 원본을 절반(12MP)으로 읽어도 남는다.
	 * 화면이 긴 변 2048px로 줄여 올린 파일은 예산 안이라 건너뛰지 않는다.
	 */
	private BufferedImage decodeSkippingPixels(ImageFormat format, byte[] original, ImageHeader.Size size)
			throws IOException {
		ImageReader reader = ImageIO.getImageReadersByFormatName(format == ImageFormat.JPEG ? "jpeg" : "png").next();
		try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(original))) {
			reader.setInput(input, true, true);
			// 리더가 이 파일을 풀어 줄 픽셀 형식
			int decodedType = reader.getImageTypes(0).next().getBufferedImageType();
			int bytesPerPixel = decodedType == BufferedImage.TYPE_3BYTE_BGR ? BYTES_PER_OPAQUE_PIXEL
					: BYTES_PER_OTHER_PIXEL;
			int step = 1;
			while (size.pixels() / ((long) step * step) * bytesPerPixel > decodeBudgetBytes) {
				step++;
			}
			ImageReadParam param = reader.getDefaultReadParam();
			param.setSourceSubsampling(step, step, 0, 0);
			return reader.read(0, param);
		}
		finally {
			reader.dispose();
		}
	}

	/**
	 * WebP는 건너뛰며 읽을 수 없다. dwebp(외부 프로세스)가 통째로 풀어 PNG로 넘겨주기 때문이다.
	 * 그래서 예산을 넘는 WebP는 풀지 않고 거부한다. 기본 예산에서 약 560만 픽셀(예: 2800x2000)까지 받는다.
	 */
	private BufferedImage decodeWebp(byte[] original, ImageHeader.Size size) throws IOException {
		if (size.pixels() * BYTES_PER_OTHER_PIXEL > decodeBudgetBytes) {
			throw new ImageRejectedException(ImageFailureReason.PIXEL_LIMIT_EXCEEDED,
					"WebP %dx%d는 디코딩 예산을 넘는다".formatted(size.width(), size.height()));
		}
		return ImmutableImage.loader().detectOrientation(false).detectMetadata(false).fromBytes(original).awt();
	}

	// 크기를 줄이는 코드가 바로 다루는 형식(픽셀당 3~4바이트 컬러)으로 맞춘다. 흑백, 팔레트, 16비트는 여기서 바뀐다.
	private static BufferedImage toScalableType(BufferedImage decoded) {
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

	/**
	 * 이 이미지에 맞는 품질을 찾는다: 변환한 결과를 다시 풀어 변환 전과 견준 값(SSIM)이 기준 이상인 품질 가운데 가장 낮은 것.
	 * 품질 후보는 min, min+step, ..., max다. 품질이 높을수록 SSIM이 높다고 보고 가운데부터 반씩 좁힌다(후보 7개면 3번 해 본다).
	 * 가장 높은 품질도 기준을 못 넘으면 가장 높은 품질의 결과를 쓴다. 이미지를 실패시키지 않는다.
	 * 해 볼 때마다 cwebp와 dwebp를 한 번씩 더 실행하므로 고정 품질보다 오래 걸린다(docs/performance.md 1번).
	 */
	private byte[] encodeSearchingQuality(ImmutableImage image) {
		int low = 0;
		int high = (qualitySearch.maxQuality() - qualitySearch.minQuality()) / qualitySearch.step();
		byte[] chosen = null;
		int chosenQuality = -1;
		// 모든 후보가 기준을 못 넘으면 마지막으로 해 본 것이 가장 높은 품질이다.
		byte[] lastTried = null;
		int lastQuality = -1;
		while (low <= high) {
			int middle = (low + high) / 2;
			lastQuality = qualitySearch.minQuality() + middle * qualitySearch.step();
			lastTried = encode(image, lastQuality);
			if (Ssim.of(image.awt(), decodeToCompare(lastTried)) >= qualitySearch.minSsim()) {
				chosen = lastTried;
				chosenQuality = lastQuality;
				high = middle - 1;
			}
			else {
				low = middle + 1;
			}
		}
		if (chosen == null) {
			log.debug("가로 {}: 품질 {}도 SSIM {}을 못 넘어 그대로 씀", image.width, lastQuality, qualitySearch.minSsim());
			return lastTried;
		}
		log.debug("가로 {}: 품질 {}", image.width, chosenQuality);
		return chosen;
	}

	// cwebp를 외부 프로세스로 실행한다(docs/decisions/image.md "WebP 인코딩"). 스레드가 인터럽트되면 프로세스를 끝내고 IOException을 던진다.
	private static byte[] encode(ImmutableImage image, int quality) {
		try {
			return image.bytes(WebpWriter.DEFAULT.withQ(quality));
		}
		catch (IOException e) {
			throw new IllegalStateException("WebP 변환 실패", e);
		}
	}

	// 방금 만든 WebP를 다시 픽셀로 푼다(dwebp 외부 프로세스). 가장 큰 것이 가로 1920이라 디코딩 예산을 따로 보지 않는다.
	private static BufferedImage decodeToCompare(byte[] webp) {
		try {
			return ImmutableImage.loader().detectOrientation(false).detectMetadata(false).fromBytes(webp).awt();
		}
		catch (IOException e) {
			throw new IllegalStateException("변환한 WebP를 다시 읽지 못함", e);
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
