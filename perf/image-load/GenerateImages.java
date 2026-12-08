import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/**
 * 성능 측정 계획 3번의 부하 파일을 만든다(JDK만 있으면 된다).
 *   java -Xmx2g perf/image-load/GenerateImages.java <출력 폴더> [JPEG 장수=20]
 * - photo-NN.jpg: 6000x8000(48MP) JPEG. 장마다 내용이 달라서 내용 해시가 다르다.
 * - bomb.png: 헤더는 20000x20000(4억 픽셀)인데 파일은 1MB 남짓인 PNG(압축 폭탄). 풀면 1.2GB다.
 */
public class GenerateImages {

	public static void main(String[] args) throws IOException {
		Path dir = Path.of(args[0]);
		int count = args.length > 1 ? Integer.parseInt(args[1]) : 20;
		Files.createDirectories(dir);

		BufferedImage photo = new BufferedImage(6000, 8000, BufferedImage.TYPE_3BYTE_BGR);
		for (int i = 1; i <= count; i++) {
			paint(photo, new Random(i));
			File file = dir.resolve("photo-%02d.jpg".formatted(i)).toFile();
			writeJpeg(photo, file, 0.85f);
			System.out.printf("%s %,d bytes%n", file.getName(), file.length());
		}

		File bomb = dir.resolve("bomb.png").toFile();
		writeBombPng(bomb, 20000, 20000);
		System.out.printf("%s %,d bytes%n", bomb.getName(), bomb.length());
	}

	// 사진과 비슷하게: 부드러운 바탕 + 큰 색 면 + 센서 잡음. 잡음이 있어야 JPEG 크기가 실제 사진과 비슷해진다.
	private static void paint(BufferedImage image, Random random) {
		int width = image.getWidth();
		int height = image.getHeight();
		Graphics2D g = image.createGraphics();
		g.setPaint(new GradientPaint(0, 0, color(random), width, height, color(random)));
		g.fillRect(0, 0, width, height);
		for (int i = 0; i < 60; i++) {
			g.setColor(color(random));
			g.fillOval(random.nextInt(width), random.nextInt(height), 200 + random.nextInt(2000),
					200 + random.nextInt(2000));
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

	// 8비트 RGB PNG를 한 줄씩 압축해 쓴다. 모든 픽셀이 0이라 1.2GB가 1MB 남짓으로 줄어든다.
	private static void writeBombPng(File file, int width, int height) throws IOException {
		try (OutputStream out = Files.newOutputStream(file.toPath())) {
			out.write(new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' });
			java.io.ByteArrayOutputStream header = new java.io.ByteArrayOutputStream();
			DataOutputStream ihdr = new DataOutputStream(header);
			ihdr.writeInt(width);
			ihdr.writeInt(height);
			// 비트 깊이 8, 색 종류 2(RGB), 압축 0, 필터 0, 인터레이스 없음
			ihdr.write(new byte[] { 8, 2, 0, 0, 0 });
			writeChunk(out, "IHDR", header.toByteArray());

			java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
			Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
			byte[] row = new byte[1 + width * 3];
			byte[] buffer = new byte[64 * 1024];
			for (int y = 0; y < height; y++) {
				deflater.setInput(row);
				while (!deflater.needsInput()) {
					data.write(buffer, 0, deflater.deflate(buffer));
				}
			}
			deflater.finish();
			while (!deflater.finished()) {
				data.write(buffer, 0, deflater.deflate(buffer));
			}
			deflater.end();
			writeChunk(out, "IDAT", data.toByteArray());
			writeChunk(out, "IEND", new byte[0]);
		}
	}

	private static void writeChunk(OutputStream out, String type, byte[] data) throws IOException {
		DataOutputStream chunk = new DataOutputStream(out);
		byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
		CRC32 crc = new CRC32();
		crc.update(typeBytes);
		crc.update(data);
		chunk.writeInt(data.length);
		chunk.write(typeBytes);
		chunk.write(data);
		chunk.writeInt((int) crc.getValue());
		chunk.flush();
	}

}
