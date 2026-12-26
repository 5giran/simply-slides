-- 예약 정리가 후보를 찾는 조회의 실행 계획. EXPLAIN ANALYZE는 쿼리를 실제로 실행하고 읽은 행 수와 걸린 시간을 보여 준다.
-- 앱(JPA)이 보내는 문장과 같은 모양이다: DeckRepository.findUnusedSince, ImageFileRepository.findUnused, DeckRepository.findExistingIds.

SELECT '1. 오래 쓰이지 않은 덱 100개: 인덱스 있음' AS q;
EXPLAIN ANALYZE SELECT d.* FROM deck d
WHERE d.last_used_at < UTC_TIMESTAMP(6) - INTERVAL 181 DAY ORDER BY d.last_used_at, d.id LIMIT 100\G

SELECT '2. 오래 쓰이지 않은 덱 100개: 인덱스 없음' AS q;
EXPLAIN ANALYZE SELECT d.* FROM deck d IGNORE INDEX (idx_deck_last_used)
WHERE d.last_used_at < UTC_TIMESTAMP(6) - INTERVAL 181 DAY ORDER BY d.last_used_at, d.id LIMIT 100\G

SELECT '3. 지울 덱이 없을 때: 인덱스 있음' AS q;
EXPLAIN ANALYZE SELECT d.* FROM deck d
WHERE d.last_used_at < UTC_TIMESTAMP(6) - INTERVAL 1000 DAY ORDER BY d.last_used_at, d.id LIMIT 100\G

SELECT '4. 지울 덱이 없을 때: 인덱스 없음' AS q;
EXPLAIN ANALYZE SELECT d.* FROM deck d IGNORE INDEX (idx_deck_last_used)
WHERE d.last_used_at < UTC_TIMESTAMP(6) - INTERVAL 1000 DAY ORDER BY d.last_used_at, d.id LIMIT 100\G

SELECT '5. 어느 덱도 쓰지 않는 이미지 파일(50개, 상한 100)' AS q;
EXPLAIN ANALYZE SELECT f.* FROM image_file f
WHERE f.created_at < UTC_TIMESTAMP(6) - INTERVAL 1 DAY
  AND NOT EXISTS (SELECT 1 FROM deck_image i WHERE i.image_file_id = f.id)
ORDER BY f.id LIMIT 100\G

SELECT '6. 어느 덱도 쓰지 않는 이미지 파일(상한 10: 채워지면 멈춘다)' AS q;
EXPLAIN ANALYZE SELECT f.* FROM image_file f
WHERE f.created_at < UTC_TIMESTAMP(6) - INTERVAL 1 DAY
  AND NOT EXISTS (SELECT 1 FROM deck_image i WHERE i.image_file_id = f.id)
ORDER BY f.id LIMIT 10\G

SELECT '7. PDF 파일 정리: 덱 500개가 있는지' AS q;
EXPLAIN ANALYZE SELECT d.id FROM deck d WHERE d.id IN (
  SELECT 1 + (seq * 199) FROM (
    WITH RECURSIVE n(seq) AS (SELECT 0 UNION ALL SELECT seq + 1 FROM n WHERE seq < 499) SELECT seq FROM n) s)\G
