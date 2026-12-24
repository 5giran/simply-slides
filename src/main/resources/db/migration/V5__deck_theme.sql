-- 덱의 테마(#56). 테마의 이름을 글자로 저장한다(slide.layout과 같은 방식).
-- 목록은 서버의 Theme enum이 정하고, 색 값은 화면의 css/slide.css에 있다. DB에는 색을 두지 않는다.
-- 이미 있는 덱은 기본값 'LIGHT'(흰 바탕)가 된다. 지금까지 보이던 모습 그대로이고, 덱 버전도 바뀌지 않는다.
-- ALGORITHM=INSTANT: 행을 다시 쓰지 않고 표의 정의만 바꾼다. 이 방식으로 못 하는 경우에는 조용히 표를 복사하지 않고 실패한다.
ALTER TABLE deck
    ADD COLUMN theme VARCHAR(20) NOT NULL DEFAULT 'LIGHT',
    ALGORITHM = INSTANT;
