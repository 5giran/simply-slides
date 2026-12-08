package com.simplyslides.common.config;

import java.time.Duration;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * S3 API 클라이언트. R2와 MinIO가 모두 S3 API를 따르므로 AWS SDK를 그대로 쓰고 접속 주소만 바꾼다.
 */
@Configuration(proxyBeanMethods = false)
public class StorageConfig {

	// 저장소 호출 하나(재시도 포함)가 기다리는 최대 시간. 완료 알림 요청이 저장소 장애에 묶이지 않게 한다.
	static final Duration API_CALL_TIMEOUT = Duration.ofSeconds(10);

	@Bean
	S3Client s3Client(StorageProperties properties) {
		return S3Client.builder()
			.endpointOverride(properties.endpoint())
			.region(Region.of(properties.region()))
			.credentialsProvider(credentials(properties))
			// 버킷 이름을 호스트가 아니라 경로에 둔다(http://host/bucket/key). MinIO는 이 방식만 받고 R2는 둘 다 받는다.
			.forcePathStyle(true)
			// SDK가 요청마다 붙이는 추가 체크섬을 끈다. S3가 아닌 저장소(R2, MinIO)가 모두 받는 요청 모양으로 맞춘다.
			.requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
			.responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
			.overrideConfiguration(config -> config.apiCallTimeout(API_CALL_TIMEOUT))
			.build();
	}

	/** presigned URL에 서명만 한다(저장소에 접속하지 않는다). 주소가 서명에 들어가므로 브라우저가 쓸 주소로 만든다. */
	@Bean
	S3Presigner s3Presigner(StorageProperties properties) {
		return S3Presigner.builder()
			.endpointOverride(properties.presignEndpoint())
			.region(Region.of(properties.region()))
			.credentialsProvider(credentials(properties))
			.serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
			.build();
	}

	/**
	 * 로컬·테스트의 MinIO에 버킷 두 개를 만들고 공개 버킷에 "누구나 읽기"를 건다.
	 * 운영(R2)에서는 켜지 않는다. 버킷과 공개 설정은 미리 만들어 두고, 앱의 키에는 버킷을 만들 권한을 주지 않는다.
	 */
	@Bean
	ApplicationRunner storageBuckets(S3Client s3, StorageProperties properties) {
		return args -> {
			if (!properties.createBuckets()) {
				return;
			}
			for (String bucket : new String[] { properties.privateBucket(), properties.publicBucket() }) {
				try {
					s3.createBucket(request -> request.bucket(bucket));
				}
				catch (BucketAlreadyOwnedByYouException alreadyThere) {
					// 다시 시작한 경우다.
				}
			}
			s3.putBucketPolicy(request -> request.bucket(properties.publicBucket()).policy("""
					{"Version": "2012-10-17", "Statement": [{"Effect": "Allow", "Principal": "*",
					  "Action": "s3:GetObject", "Resource": "arn:aws:s3:::%s/*"}]}
					""".formatted(properties.publicBucket())));
		};
	}

	private static StaticCredentialsProvider credentials(StorageProperties properties) {
		return StaticCredentialsProvider
			.create(AwsBasicCredentials.create(properties.accessKey(), properties.secretKey()));
	}

}
