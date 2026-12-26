package com.simplyslides.image;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어느 덱도 쓰지 않는 이미지 파일 하나를 지운다: DB의 행과 저장소의 파일(크기별 WebP, 원본).
 * 예약 작업(ImageFileCleanupJob)이 후보마다 부른다. 트랜잭션 경계가 메서드 하나라서 따로 뺐다
 * (같은 클래스 안에서 부르면 @Transactional이 걸리지 않는다).
 *
 * 순서: 행을 지운다(아직 커밋하지 않는다) → 저장소의 파일을 지운다 → 커밋한다.
 *
 * 지켜야 하는 것은 "행이 있으면 파일도 있다"이다. 같은 사진을 다시 올리면 변환하지 않고 있던 행을 그대로 쓰기 때문에(ImageProcessor),
 * 행은 남고 파일만 없으면 그 덱은 깨진 이미지를 받는다. 반대로 파일만 남는 것은 저장 공간을 조금 잃을 뿐이다.
 *
 * - 왜 행 삭제를 커밋하기 전에 파일을 지우나: 커밋하고 나서 지우면, 그 사이에 같은 사진의 업로드가 "행이 없다"를 보고
 *   파일을 새로 올리고 행을 만든다. 뒤늦게 도는 파일 삭제가 그 새 파일을 지운다.
 *   커밋 전에는 지운 행의 잠금을 이 트랜잭션이 쥐고 있다. 같은 사진의 업로드는 아직 보이는 옛 행을 가리키려다
 *   FK 검사에서 이 잠금을 기다리고, 커밋 뒤에 "행이 없어졌다"는 오류를 받아 처음부터 다시 변환한다(ImageProcessor.process).
 *   그때는 파일 삭제가 이미 끝나 있어서, 새로 올린 파일을 지울 것이 없다.
 * - 저장소 삭제가 실패해도 행 삭제는 커밋한다. 되돌리면(롤백) 일부 파일만 지워진 채로 행이 남는다.
 *
 * 저장소를 부르는 동안 DB 커넥션 하나와 행 잠금 하나를 쥐고 있다. 이 서비스의 다른 곳에서는 피하는 방식이다(ImageProcessor는 트랜잭션 없이 돈다).
 * 여기서는 위의 순서를 지키려고 받아들였다. 묶는 것: 호출 하나의 시간 상한(StorageConfig의 apiCallTimeout),
 * 파일 하나에 호출 네 번 이하, 예약 스레드 하나라서 동시에 하나.
 */
@Component
public class ImageFileRemover {

	private static final Logger log = LoggerFactory.getLogger(ImageFileRemover.class);

	public enum Outcome {

		/** 행과 저장소의 파일을 지웠다. */
		REMOVED,
		/** 후보로 읽힌 뒤에 덱 이미지가 이 파일을 가리키기 시작했다. 아무것도 건드리지 않았다. */
		IN_USE,
		/** 행은 지웠지만 저장소의 파일을 다 지우지 못했다. 남은 파일은 로그에 적었다. */
		FILES_LEFT

	}

	private final ImageFileRepository imageFiles;

	private final ImageStorage storage;

	ImageFileRemover(ImageFileRepository imageFiles, ImageStorage storage) {
		this.imageFiles = imageFiles;
		this.storage = storage;
	}

	@Transactional
	public Outcome removeIfUnused(ImageFile file) {
		if (imageFiles.deleteIfUnused(file.getId()) == 0) {
			return Outcome.IN_USE;
		}
		try {
			storage.deleteFile(file);
			return Outcome.REMOVED;
		}
		catch (RuntimeException storageFailed) {
			// 예외를 밖으로 던지면 트랜잭션이 롤백되어 행이 되살아난다. 여기서 잡고 결과로 알린다.
			// 남은 파일은 어느 행도 가리키지 않아서 다음 실행이 찾지 못한다. 같은 사진이 다시 올라오면 같은 이름으로 덮여 다시 관리된다.
			log.error("이미지 파일 {}의 저장소 파일을 다 지우지 못함. 행은 지웠다. 남았을 수 있는 키: 공개 버킷 {}/, 비공개 버킷 {}", file.getId(),
					file.getContentHash(), file.getOriginalKey(), storageFailed);
			return Outcome.FILES_LEFT;
		}
	}

}
