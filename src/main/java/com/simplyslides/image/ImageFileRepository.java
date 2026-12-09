package com.simplyslides.image;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ImageFileRepository extends JpaRepository<ImageFile, Long> {

	// 유니크 인덱스(uk_image_file_content_hash)로 한 건을 찾는다.
	Optional<ImageFile> findByContentHash(String contentHash);
}
