-- docs/erd.md의 테이블. 시각은 모두 UTC로 저장한다(앱이 값을 넣는다).
-- 해시 컬럼은 16진수 64글자라서 ascii로 두고 바이트 그대로 비교한다(ascii_bin).

-- 발표자료 한 벌
CREATE TABLE deck (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    title            VARCHAR(200) NOT NULL,
    -- 토큰 원문은 저장하지 않는다. SHA-256 해시(16진수 64글자)만 둔다.
    edit_token_hash  CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    share_token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 덱이나 슬라이드를 바꾸는 모든 요청이 같은 트랜잭션에서 1 올린다(If-Match, ETag, PDF 캐시 키).
    version          BIGINT       NOT NULL DEFAULT 0,
    created_at       DATETIME(6)  NOT NULL,
    updated_at       DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    -- 모든 요청이 "토큰 해시 → 덱" 조회로 시작한다. 유니크 인덱스가 조회 경로다.
    UNIQUE KEY uk_deck_edit_token_hash (edit_token_hash),
    UNIQUE KEY uk_deck_share_token_hash (share_token_hash)
);

-- 슬라이드 한 장
CREATE TABLE slide (
    id       BIGINT      NOT NULL AUTO_INCREMENT,
    deck_id  BIGINT      NOT NULL,
    -- 0부터 빈틈없이 이어진다. 0은 앞표지, 마지막은 뒷표지.
    position INT         NOT NULL,
    layout   VARCHAR(20) NOT NULL,
    -- 레이아웃마다 칸 구성이 달라서 JSON 한 칸에 둔다. 규칙은 저장 직전에 서버가 검사한다.
    content  JSON        NOT NULL,
    PRIMARY KEY (id),
    -- 유니크가 아니다. MySQL은 유니크 제약을 행마다 즉시 검사해서, 순서를 한 칸씩 미는 도중에 겹치면 실패한다.
    KEY idx_slide_deck_position (deck_id, position),
    CONSTRAINT fk_slide_deck FOREIGN KEY (deck_id) REFERENCES deck (id) ON DELETE CASCADE
);

-- 이미지 파일. 내용 해시 기준으로 전역에 한 벌만 둔다.
CREATE TABLE image_file (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    content_hash   CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_key   VARCHAR(255) NOT NULL,
    width          INT          NOT NULL,
    height         INT          NOT NULL,
    -- 대표 색 (#rrggbb). 처리가 끝나기 전에는 비어 있다.
    dominant_color CHAR(7) CHARACTER SET ascii COLLATE ascii_bin NULL,
    -- 크기별 WebP까지 만들어졌는가
    processed      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_image_file_content_hash (content_hash)
);

-- 덱이 쓰는 이미지 (가져오기 한 건)
CREATE TABLE deck_image (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    deck_id           BIGINT       NOT NULL,
    -- 처리 전에는 해시를 몰라서 비어 있다.
    image_file_id     BIGINT       NULL,
    source            VARCHAR(10)  NOT NULL,
    status            VARCHAR(12)  NOT NULL,
    failure_reason    VARCHAR(32)  NULL,
    -- 출처 표기 (Pexels 작가와 링크)
    author_name       VARCHAR(200) NULL,
    author_url        VARCHAR(500) NULL,
    source_url        VARCHAR(500) NULL,
    -- 상태가 마지막으로 바뀐 시각. 공유 조회의 ETag에 들어간다.
    status_changed_at DATETIME(6)  NOT NULL,
    created_at        DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    -- 같은 덱에 같은 사진은 한 번만. 처리 전(NULL) 행끼리는 충돌하지 않는다.
    UNIQUE KEY uk_deck_image_deck_file (deck_id, image_file_id),
    KEY idx_deck_image_deck_status (deck_id, status),
    KEY idx_deck_image_file (image_file_id),
    CONSTRAINT fk_deck_image_deck FOREIGN KEY (deck_id) REFERENCES deck (id) ON DELETE CASCADE,
    -- 파일은 여러 덱이 함께 쓴다. 덱 이미지가 남아 있는 파일은 지울 수 없다.
    CONSTRAINT fk_deck_image_file FOREIGN KEY (image_file_id) REFERENCES image_file (id)
);

-- PDF 내보내기 작업
CREATE TABLE pdf_export (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    deck_id        BIGINT       NOT NULL,
    deck_version   BIGINT       NOT NULL,
    status         VARCHAR(12)  NOT NULL,
    file_key       VARCHAR(255) NULL,
    failure_reason VARCHAR(64)  NULL,
    created_at     DATETIME(6)  NOT NULL,
    updated_at     DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    -- 같은 버전의 PDF는 하나만 만든다.
    UNIQUE KEY uk_pdf_export_deck_version (deck_id, deck_version),
    CONSTRAINT fk_pdf_export_deck FOREIGN KEY (deck_id) REFERENCES deck (id) ON DELETE CASCADE
);
