-- 삭제 문장 하나가 잡는 잠금. 트랜잭션을 열어 지우고, 잡힌 잠금을 센 뒤 되돌린다(ROLLBACK). 데이터는 바뀌지 않는다.
-- performance_schema.data_locks는 지금 잡혀 있는 InnoDB 잠금을 보여 준다. 이 접속 말고는 아무도 쓰지 않을 때 돌린다.

SELECT '1. 덱 하나(슬라이드 2, 덱 이미지 2)를 지울 때' AS q;
START TRANSACTION;
DELETE FROM deck WHERE id = 667 AND last_used_at < UTC_TIMESTAMP(6) - INTERVAL 181 DAY;
SELECT ROW_COUNT() AS deleted;
SELECT object_name, index_name, lock_type, lock_mode, COUNT(*) AS locks
FROM performance_schema.data_locks GROUP BY 1, 2, 3, 4 ORDER BY 1, 2, 3, 4;
ROLLBACK;

SELECT '2. 상한까지 찬 덱(슬라이드 100, 덱 이미지 300, PDF 작업 3)을 지울 때' AS q;
START TRANSACTION;
SET @started = NOW(6);
DELETE FROM deck WHERE id = 100001 AND last_used_at < UTC_TIMESTAMP(6) - INTERVAL 181 DAY;
SELECT ROW_COUNT() AS deleted, TIMESTAMPDIFF(MICROSECOND, @started, NOW(6)) / 1000 AS delete_ms;
SELECT object_name, index_name, lock_type, lock_mode, COUNT(*) AS locks
FROM performance_schema.data_locks GROUP BY 1, 2, 3, 4 ORDER BY 1, 2, 3, 4;
SELECT COUNT(*) AS total_locks FROM performance_schema.data_locks;
ROLLBACK;

SELECT '3. 후보로 읽힌 뒤 다시 쓰인 덱(조건이 맞지 않아 0행)' AS q;
START TRANSACTION;
DELETE FROM deck WHERE id = 1 AND last_used_at < UTC_TIMESTAMP(6) - INTERVAL 181 DAY;
SELECT ROW_COUNT() AS deleted;
SELECT object_name, index_name, lock_type, lock_mode, COUNT(*) AS locks
FROM performance_schema.data_locks GROUP BY 1, 2, 3, 4 ORDER BY 1, 2, 3, 4;
ROLLBACK;

SELECT '4. 어느 덱도 쓰지 않는 이미지 파일을 지울 때' AS q;
START TRANSACTION;
DELETE FROM image_file f WHERE f.id = 2000 AND NOT EXISTS (SELECT 1 FROM deck_image i WHERE i.image_file_id = f.id);
SELECT ROW_COUNT() AS deleted;
SELECT object_name, index_name, lock_type, lock_mode, COUNT(*) AS locks
FROM performance_schema.data_locks GROUP BY 1, 2, 3, 4 ORDER BY 1, 2, 3, 4;
ROLLBACK;

SELECT '5. 덱이 쓰고 있는 이미지 파일(조건이 맞지 않아 0행)' AS q;
START TRANSACTION;
DELETE FROM image_file f WHERE f.id = 2001 AND NOT EXISTS (SELECT 1 FROM deck_image i WHERE i.image_file_id = f.id);
SELECT ROW_COUNT() AS deleted;
SELECT object_name, index_name, lock_type, lock_mode, COUNT(*) AS locks
FROM performance_schema.data_locks GROUP BY 1, 2, 3, 4 ORDER BY 1, 2, 3, 4;
ROLLBACK;

SELECT '6. 인덱스 크기(MB)' AS q;
SELECT index_name, ROUND(stat_value * @@innodb_page_size / 1024 / 1024, 1) AS mb
FROM mysql.innodb_index_stats
WHERE database_name = DATABASE() AND table_name = 'deck' AND stat_name = 'size';
