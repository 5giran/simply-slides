package com.simplyslides.support;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import javax.imageio.ImageIO;

/**
 * 테스트용 이미지 파일을 만든다. 부를 때마다 내용이 달라서(무작위 무늬) 내용 해시도 다르다.
 * 같은 파일이 필요한 테스트는 만든 바이트를 다시 쓴다.
 */
public final class TestImages {

	private TestImages() {
	}

	public static byte[] jpeg(int width, int height) {
		return encode(picture(width, height, BufferedImage.TYPE_INT_RGB), "jpg");
	}

	public static byte[] png(int width, int height) {
		return encode(picture(width, height, BufferedImage.TYPE_INT_RGB), "png");
	}

	/** 가운데에 투명한 구멍이 뚫린 PNG. */
	public static byte[] pngWithHole(int width, int height) {
		BufferedImage image = picture(width, height, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = image.createGraphics();
		g.setComposite(AlphaComposite.Clear);
		g.fillRect(width / 4, height / 4, width / 2, height / 2);
		g.dispose();
		return encode(image, "png");
	}

	/**
	 * 헤더에는 width x height라고 적혀 있지만 파일은 작은 PNG(압축 폭탄). 모든 픽셀이 0이라 수천 분의 1로 압축된다.
	 * 픽셀을 메모리에 올리지 않고 한 줄씩 압축해 쓴다. 1비트 흑백이라 20000x20000도 수십 KB다.
	 */
	public static byte[] hugePng(int width, int height) {
		try {
			ByteArrayOutputStream png = new ByteArrayOutputStream();
			png.write(new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' });
			ByteArrayOutputStream header = new ByteArrayOutputStream();
			DataOutputStream ihdr = new DataOutputStream(header);
			ihdr.writeInt(width);
			ihdr.writeInt(height);
			// 비트 깊이 1, 색 종류 0(흑백), 압축 0, 필터 0, 인터레이스 없음
			ihdr.write(new byte[] { 1, 0, 0, 0, 0 });
			writeChunk(png, "IHDR", header.toByteArray());

			ByteArrayOutputStream data = new ByteArrayOutputStream();
			try (DeflaterOutputStream deflate = new DeflaterOutputStream(data, new Deflater(Deflater.BEST_SPEED))) {
				// 한 줄 = 필터 종류 1바이트 + 픽셀(8개가 1바이트)
				byte[] row = new byte[1 + (width + 7) / 8];
				for (int y = 0; y < height; y++) {
					deflate.write(row);
				}
			}
			writeChunk(png, "IDAT", data.toByteArray());
			writeChunk(png, "IEND", new byte[0]);
			return png.toByteArray();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
		DataOutputStream chunk = new DataOutputStream(out);
		byte[] typeBytes = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		CRC32 crc = new CRC32();
		crc.update(typeBytes);
		crc.update(data);
		chunk.writeInt(data.length);
		chunk.write(typeBytes);
		chunk.write(data);
		chunk.writeInt((int) crc.getValue());
	}

	// 사진처럼 색이 부드럽게 바뀌는 바탕에 무작위 사각형을 얹는다.
	private static BufferedImage picture(int width, int height, int type) {
		Random random = new Random(ThreadLocalRandom.current().nextLong());
		BufferedImage image = new BufferedImage(width, height, type);
		Graphics2D g = image.createGraphics();
		g.setPaint(new GradientPaint(0, 0, randomColor(random), width, height, randomColor(random)));
		g.fillRect(0, 0, width, height);
		for (int i = 0; i < 40; i++) {
			g.setColor(randomColor(random));
			g.fillRect(random.nextInt(width), random.nextInt(height), 1 + random.nextInt(Math.max(1, width / 4)),
					1 + random.nextInt(Math.max(1, height / 4)));
		}
		g.dispose();
		return image;
	}

	private static Color randomColor(Random random) {
		return new Color(random.nextInt(256), random.nextInt(256), random.nextInt(256));
	}

	private static byte[] encode(BufferedImage image, String format) {
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(image, format, out);
			return out.toByteArray();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
