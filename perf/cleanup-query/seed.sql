SET SESSION cte_max_recursion_depth = 1000000;

-- 덱 100,000개. 149개만 181일보다 오래 쓰이지 않았고(667의 배수), 나머지는 최근 170일 안에 고르게 쓰였다.
INSERT INTO deck (id, title, edit_token_hash, share_token_hash, version, created_at, updated_at, last_used_at)
WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 100000)
SELECT i, CONCAT('덱 ', i), SHA2(CONCAT('e', i), 256), SHA2(CONCAT('s', i), 256), 1,
       UTC_TIMESTAMP(6) - INTERVAL 400 DAY, UTC_TIMESTAMP(6) - INTERVAL 400 DAY,
       CASE WHEN i % 667 = 0 THEN UTC_TIMESTAMP(6) - INTERVAL (182 + i % 100) DAY
            ELSE UTC_TIMESTAMP(6) - INTERVAL (i % 170) DAY - INTERVAL (i % 86400) SECOND END
FROM n;

-- 슬라이드: 덱마다 표지 두 장.
INSERT INTO slide (deck_id, position, layout, content)
SELECT d.id, p.pos, 'COVER', JSON_OBJECT('title', '표지')
FROM deck d JOIN (SELECT 0 pos UNION ALL SELECT 1) p;

-- 이미지 파일 100,000개(만든 지 30일).
INSERT INTO image_file (id, content_hash, original_key, width, height, dominant_color, processed, created_at)
WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 100000)
SELECT i, SHA2(CONCAT('f', i), 256), CONCAT('originals/', SHA2(CONCAT('f', i), 256)), 1920, 1080, '#336699', TRUE,
       UTC_TIMESTAMP(6) - INTERVAL 30 DAY
FROM n;

-- 덱 이미지: 파일 하나를 덱 셋이 쓴다. 2000의 배수인 파일 50개만 아무도 쓰지 않는다.
INSERT INTO deck_image (deck_id, image_file_id, source, status, status_changed_at, created_at)
SELECT ((f.id + j.k * 33333) % 100000) + 1, f.id, 'UPLOAD', 'READY',
       UTC_TIMESTAMP(6) - INTERVAL 30 DAY, UTC_TIMESTAMP(6) - INTERVAL 30 DAY
FROM image_file f JOIN (SELECT 0 k UNION ALL SELECT 1 UNION ALL SELECT 2) j
WHERE f.id % 2000 <> 0;

-- 상한까지 찬 덱 하나(슬라이드 100장, 덱 이미지 300장, PDF 작업 3건). 덱 하나를 지우는 비용을 잰다. 200일 동안 쓰이지 않았다.
INSERT INTO deck (id, title, edit_token_hash, share_token_hash, version, created_at, updated_at, last_used_at)
VALUES (100001, '큰 덱', SHA2('big-e', 256), SHA2('big-s', 256), 5, UTC_TIMESTAMP(6) - INTERVAL 400 DAY,
        UTC_TIMESTAMP(6) - INTERVAL 400 DAY, UTC_TIMESTAMP(6) - INTERVAL 200 DAY);
INSERT INTO slide (deck_id, position, layout, content)
WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i + 1 FROM n WHERE i < 99)
SELECT 100001, i, 'STATEMENT', JSON_OBJECT('text', '한 문장') FROM n;
INSERT INTO deck_image (deck_id, image_file_id, source, status, status_changed_at, created_at)
WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 300)
SELECT 100001, i * 7 + 1, 'UPLOAD', 'READY', UTC_TIMESTAMP(6) - INTERVAL 300 DAY, UTC_TIMESTAMP(6) - INTERVAL 300 DAY FROM n;
INSERT INTO pdf_export (deck_id, deck_version, status, created_at, updated_at)
VALUES (100001, 3, 'READY', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)), (100001, 4, 'READY', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)),
       (100001, 5, 'READY', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6));

ANALYZE TABLE deck, slide, image_file, deck_image, pdf_export;
SELECT 'deck' t, COUNT(*) n FROM deck UNION ALL SELECT 'slide', COUNT(*) FROM slide UNION ALL SELECT 'image_file', COUNT(*) FROM image_file
UNION ALL SELECT 'deck_image', COUNT(*) FROM deck_image;
SELECT COUNT(*) AS old_decks FROM deck WHERE last_used_at < UTC_TIMESTAMP(6) - INTERVAL 181 DAY;
SELECT COUNT(*) AS unused_files FROM image_file f WHERE NOT EXISTS (SELECT 1 FROM deck_image i WHERE i.image_file_id = f.id);
