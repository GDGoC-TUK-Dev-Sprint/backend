-- 장소 글의 임베딩(의미 검색). vector는 JPA가 만들지 못하는 타입이라 여기서 만든다.
-- 확장을 만들 권한이 앱 계정에 없는 DB에서는 관리자 계정으로 확장을 먼저 만든다 (이미 있으면 건너뛴다).
CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE IF NOT EXISTS place_embeddings (
    place_id BIGINT PRIMARY KEY REFERENCES places (id) ON DELETE CASCADE,
    content TEXT NOT NULL,
    embedding VECTOR(3072) NOT NULL
);

-- JPA(ddl-auto)가 만들지 못하는 공간 인덱스. 테이블 생성 뒤에 실행된다.
CREATE INDEX IF NOT EXISTS idx_places_location ON places USING GIST (location);

-- 일정 항목 출처(TripItemOrigin). JPA(ddl-auto=update)는 처음 만든 enum CHECK 제약을 값이 늘어도 고치지 않아, 지금 값으로 다시 만든다.
ALTER TABLE trip_items DROP CONSTRAINT IF EXISTS trip_items_origin_check;
ALTER TABLE trip_items ADD CONSTRAINT trip_items_origin_check CHECK (origin IN ('SELECTED', 'AUTO_FILL', 'MEAL'));
