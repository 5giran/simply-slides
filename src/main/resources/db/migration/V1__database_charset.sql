-- 이 뒤에 만드는 모든 테이블의 기본 문자 집합을 고정한다.
-- 왜: 슬라이드 글자에 이모지가 들어올 수 있고(utf8mb4), DB를 어떤 옵션으로 만들었든 같은 정렬 규칙을 쓰게 한다.
-- 이름 없는 ALTER DATABASE는 현재 접속한 데이터베이스에 적용된다.
ALTER DATABASE CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
