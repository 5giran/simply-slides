import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/**
 * 성능 측정 계획 8번의 덱에 넣을 사진을 만든다(JDK만 있으면 된다).
 *   java perf/pdf-load/GeneratePhotos.java <출력 폴더> [장수=20]
 * photo-NN.jpg: 4000x3000(12MP, 휴대폰 사진 크기) JPEG. 장마다 내용이 달라서 내용 해시가 다르다.
 * PDF에는 서버가 만든 1080 크기가 들어가므로 원본 크기는 렌더링 시간을 바꾸지 않는다. 사진과 비슷한 내용이면 된다.
 */
public class GeneratePhotos {

	public static void main(String[] args) throws IOException {
		Path dir = Path.of(args[0]);
		int count = args.length > 1 ? Integer.parseInt(args[1]) : 20;
		Files.createDirectories(dir);

		BufferedImage photo = new BufferedImage(4000, 3000, BufferedImage.TYPE_3BYTE_BGR);
		for (int i = 1; i <= count; i++) {
			paint(photo, new Random(i));
			File file = dir.resolve("photo-%02d.jpg".formatted(i)).toFile();
			writeJpeg(photo, file, 0.85f);
			System.out.printf("%s %,d bytes%n", file.getName(), file.length());
		}
	}

	// 사진과 비슷하게: 부드러운 바탕 + 큰 색 면 + 센서 잡음. 잡음이 있어야 변환된 WebP 크기가 실제 사진과 비슷해진다.
	private static void paint(BufferedImage image, Random random) {
		int width = image.getWidth();
		int height = image.getHeight();
		Graphics2D g = image.createGraphics();
		g.setPaint(new GradientPaint(0, 0, color(random), width, height, color(random)));
		g.fillRect(0, 0, width, height);
		for (int i = 0; i < 40; i++) {
			g.setColor(color(random));
			g.fillOval(random.nextInt(width), random.nextInt(height), 100 + random.nextInt(1000), 100 + random.nextInt(1000));
		}
		g.dispose();
		byte[] pixels = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
		for (int i = 0; i < pixels.length; i++) {
			int value = (pixels[i] & 0xFF) + random.nextInt(25) - 12;
			pixels[i] = (byte) Math.max(0, Math.min(255, value));
		}
	}

	private static Color color(Random random) {
		return new Color(random.nextInt(256), random.nextInt(256), random.nextInt(256));
	}

	private static void writeJpeg(BufferedImage image, File file, float quality) throws IOException {
		ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
		ImageWriteParam param = writer.getDefaultWriteParam();
		param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
		param.setCompressionQuality(quality);
		try (ImageOutputStream out = ImageIO.createImageOutputStream(file)) {
			writer.setOutput(out);
			writer.write(null, new IIOImage(image, null, null), param);
		}
		finally {
			writer.dispose();
		}
	}

}
