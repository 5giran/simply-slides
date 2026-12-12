-- 예약 정리(ImageCleanupJob)가 "오래된 FAILED / UPLOADING"만 읽게 한다.
-- 덱 이미지의 대부분은 READY이고 계속 쌓인다. 정리 대상은 늘 몇 건이다.
-- 이 인덱스가 없으면 정리할 때마다 테이블 전체를 읽는다(README "덱 이미지 정리").
CREATE INDEX idx_deck_image_status_changed ON deck_image (status, status_changed_at);
