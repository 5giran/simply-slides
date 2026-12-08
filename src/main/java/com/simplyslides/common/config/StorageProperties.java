package com.simplyslides.common.config;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 파일 저장소(S3 API) 접속 값. 운영은 Cloudflare R2, 로컬과 테스트는 MinIO다. 값은 환경 변수로만 들어온다.
 *
 * @param endpoint 앱이 저장소에 접속하는 주소
 * @param presignEndpoint 브라우저가 파일을 올릴 때 쓰는 주소. 운영은 endpoint와 같다.
 *        로컬 compose에서만 다르다(앱은 http://minio:9000, 브라우저는 http://localhost:9000).
 * @param privateBucket 올린 파일과 원본을 두는 버킷. 공개하지 않는다.
 * @param publicBucket 크기별 WebP를 두는 버킷. 이 버킷만 공개 주소로 나간다.
 * @param createBuckets 시작할 때 버킷을 만든다(로컬·테스트의 MinIO용). 운영은 false이고 버킷은 미리 만들어 둔다.
 */
@ConfigurationProperties("app.storage")
public record StorageProperties(URI endpoint, URI presignEndpoint, String region, String accessKey,
		String secretKey, String privateBucket, String publicBucket, boolean createBuckets) {
}
