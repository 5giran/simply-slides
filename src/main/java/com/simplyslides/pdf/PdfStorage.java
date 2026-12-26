package com.simplyslides.pdf;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import com.simplyslides.common.config.StorageProperties;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

/**
 * PDF 파일이 저장소 어디에 어떻게 놓이는지를 아는 곳. 비공개 버킷의 pdfs/{덱 ID}/{덱 버전}.pdf.
 * 공개 버킷에 두지 않는다. PDF는 편집 권한으로 만든 파일이라, 받을 때마다 잠깐만 유효한 주소를 새로 내준다.
 */
@Component
class PdfStorage {

	record DownloadUrl(URL url, Instant expiresAt) {
	}

	static final String PREFIX = "pdfs/";

	// 덱 ID는 0으로 시작하지 않는 숫자다. 이 모양이 아닌 키는 우리가 만든 PDF가 아니다.
	private static final Pattern KEY = Pattern.compile("pdfs/([1-9][0-9]{0,17})/[0-9]+\\.pdf");

	private final S3Client s3;

	private final S3Presigner presigner;

	private final String privateBucket;

	PdfStorage(S3Client s3, S3Presigner presigner, StorageProperties properties) {
		this.s3 = s3;
		this.presigner = presigner;
		this.privateBucket = properties.privateBucket();
	}

	/** 덱 ID와 버전이 자리를 정한다. 실패한 작업을 다시 만들면 같은 자리에 덮어쓴다. */
	static String key(long deckId, long deckVersion) {
		return PREFIX + deckId + "/" + deckVersion + ".pdf";
	}

	/** 키에 적힌 덱 ID. key()가 만든 모양(pdfs/{덱 ID}/{덱 버전}.pdf)이 아니면 비어 있다. */
	static OptionalLong deckIdOf(String key) {
		Matcher matcher = KEY.matcher(key);
		return matcher.matches() ? OptionalLong.of(Long.parseLong(matcher.group(1))) : OptionalLong.empty();
	}

	/**
	 * 저장소에 있는 PDF 파일의 키를 이름 순서로 limit개까지 읽는다. after가 있으면 그 키 다음부터 읽는다.
	 * 호출 한 번이다(S3 API는 한 번에 1,000개까지 준다). 파일의 내용은 읽지 않는다.
	 */
	List<String> listKeys(@Nullable String after, int limit) {
		return s3.listObjectsV2(list -> list.bucket(privateBucket).prefix(PREFIX).startAfter(after).maxKeys(limit))
			.contents()
			.stream()
			.map(S3Object::key)
			.toList();
	}

	/** 파일 하나를 지운다. 없는 키를 지워도 저장소는 성공으로 답한다. */
	void delete(String key) {
		s3.deleteObject(delete -> delete.bucket(privateBucket).key(key));
	}

	/**
	 * PDF를 올린다. 내려받을 때의 파일 이름(Content-Disposition)을 파일과 함께 저장한다.
	 * 덱 제목을 바꾸면 덱 버전이 오르므로, 한 버전의 제목은 하나다.
	 */
	void put(String key, byte[] pdf, String deckTitle) {
		s3.putObject(put -> put.bucket(privateBucket)
			.key(key)
			.contentType(MediaType.APPLICATION_PDF_VALUE)
			.contentDisposition(attachment(deckTitle)), RequestBody.fromBytes(pdf));
	}

	/** 이 파일 하나를 ttl 동안만 읽을 수 있는 주소. 서명만 하고 저장소에 접속하지 않는다. */
	DownloadUrl presignDownload(String key, Duration ttl) {
		PresignedGetObjectRequest presigned = presigner.presignGetObject(
				presign -> presign.signatureDuration(ttl).getObjectRequest(get -> get.bucket(privateBucket).key(key)));
		return new DownloadUrl(presigned.url(), presigned.expiration());
	}

	/**
	 * "attachment; filename="..."; filename*=UTF-8''..." 헤더 값. 한글 제목은 filename*에 RFC 5987 방식(%XX)으로 적혀서 값 전체가 ASCII다.
	 * 앞의 filename은 filename*을 모르는 옛 클라이언트용 대체 이름이다(Spring이 ASCII가 아닌 글자를 _로 바꿔 함께 넣는다). 브라우저는 filename*을 쓴다.
	 * 파일 이름에 쓸 수 없는 글자(경로 구분자, 제어 문자 등)는 _로 바꾼다.
	 */
	static String attachment(String deckTitle) {
		String name = deckTitle.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
		return ContentDisposition.attachment()
			.filename((name.isEmpty() ? "slides" : name) + ".pdf", StandardCharsets.UTF_8)
			.build()
			.toString();
	}

}
