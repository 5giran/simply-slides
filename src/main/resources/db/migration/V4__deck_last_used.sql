-- 덱이 마지막으로 쓰인 시각. 편집 토큰으로 온 요청과 공유 조회가 "쓰임"이고, 덱 하나에 하루 한 번만 고친다(DeckUsageRecorder).
-- 예약 정리(DeckCleanupJob)가 "오래 쓰이지 않은 덱"을 고르는 기준이다.
ALTER TABLE deck ADD COLUMN last_used_at DATETIME(6) NULL;

-- 이미 있는 덱은 지금 쓰인 것으로 본다. 이 컬럼이 생기기 전의 조회는 기록이 없다.
-- 마지막 수정 시각(updated_at)으로 채우면, 고치지 않고 보기만 하던 덱이 기간을 이미 채운 것으로 계산되어 정리를 켜자마자 지워진다.
UPDATE deck SET last_used_at = UTC_TIMESTAMP(6);

ALTER TABLE deck MODIFY COLUMN last_used_at DATETIME(6) NOT NULL;

-- 정리가 가장 오래 쓰이지 않은 덱부터 상한만큼만 읽게 한다. 대부분의 덱은 대상이 아니다.
-- 이 인덱스가 없으면 실행할 때마다 덱 전체를 읽고 정렬한다(docs/performance.md "오래된 덱과 쓰이지 않는 파일의 후보 조회").
CREATE INDEX idx_deck_last_used ON deck (last_used_at);
