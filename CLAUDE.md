# KOREADY Backend

KOREADY API 서버.

## 기술 스택
- Java 21, Spring Boot 4.1.1, Gradle
- Spring Data JPA, Bean Validation, Lombok
- DB: PostgreSQL + PostGIS(공간 질의). 의미 검색(pgvector)은 자유 입력·RAG를 넣을 때 쓰고 지금은 넣지 않는다. 별도 벡터 DB는 두지 않는다
- 인프라: AWS EC2(Spring Boot) + RDS PostgreSQL
- 미정: LLM 제공자. 보류: 임베딩 모델. 임의로 정하지 말고 먼저 확인한다

## 명령
- 로컬 DB(PostgreSQL + PostGIS): `docker compose up -d`. 실행·테스트 전에 먼저 띄운다
- 실행: `./gradlew bootRun` (`local` 프로필. 로그인이 생기기 전에는 헤더 `X-Dev-User-Id`로 사용자를 정한다)
- 테스트: `./gradlew test`
- DB 주소는 `DB_HOST`(기본 `localhost`)·`DB_PORT`·`DB_PASSWORD`로 받는다. 서버마다 다른 값(주소·키)은 `application.properties`에 `${이름:기본값}`으로 두고 서버에서 환경변수로 넣는다
- 헬스 체크는 actuator `/actuator/health`. 배포가 이 주소로 성공을 판단하니 막거나 경로를 바꾸지 않는다
- 장소·통계 적재 (원본 파일이 있는 사람만): 환경변수 `KOREADY_RAW_DIR`에 원본 폴더를 두고 `./gradlew bootRun --args='--spring.profiles.active=loader'`. 끝나면 종료한다

## 패키지 구조
루트 패키지 `com.tukorea.gdgoc.koready`. 도메인별로 나누고(`domain/<도메인>/`), 도메인 안은 계층(`controller`·`service`·`repository`·`entity`·`dto`·`config`)으로 나눈다 (DDD-lite).
- 하위 패키지는 넣을 클래스가 있을 때만 만든다
- 새 API는 다루는 개념의 도메인에 두고, 여러 도메인을 쓰는 API는 결과의 주인 도메인에 둔다
- 외부 API 클라이언트는 `infra/<외부 서비스>/`에 두고 서비스가 부른다. 키·시간 제한·실패 변환(`502 EXTERNAL_API_FAILED`)은 그 클라이언트 한곳에서 한다
- 다른 패키지에서 쓰지 않는 클래스·메서드는 package-private으로 둔다
- 테스트는 대상과 같은 패키지에 두고, MockMvc로 API를 보는 테스트는 도메인 패키지 바로 아래에 둔다

### 도메인 규칙 (DDD-lite)
- 엔티티에는 setter를 두지 않는다. 만들기는 정적 팩터리(`Trip.create`), 바꾸기는 이름 있는 메서드로 하고, 검사도 그 메서드 안에 둔다 (이미 확정한 여행을 다시 확정하면 `Trip.confirm()`이 막는다). 확정한 여행도 조건·동선은 고칠 수 있다. 기본 생성자는 `protected`
- 애그리거트: `Trip`이 루트이고 `TripDay`·`TripItem`·`Leg`가 그 아래다. 이것들을 만들고 바꾸고 지우는 코드(동선·일정 편집)는 `trip` 도메인에 두고, 다른 도메인은 `TripService`를 거친다
- 여행을 만들거나 바꾸는 `TripService` 메서드(만들기·조건 다시 저장·확정 등)는 먼저 `lockUser`로 사용자 행을 잠근다. 잠그지 않으면 겹친 요청끼리 한쪽 변경이 덮어써진다
- 다른 도메인의 Repository는 조회에만 쓴다. 다른 도메인의 엔티티를 만들거나 바꾸는 일은 그 도메인 서비스 메서드를 부른다
- 도메인 의존은 한 방향이다. `place`·`user`는 다른 도메인을 쓰지 않고, 서로 써야 할 것 같으면 순환을 만들지 말고 쓰는 쪽에서 조합한다
- 컨트롤러는 엔티티를 반환하지 않고 dto로 바꿔 준다

### 다른 도메인에서 쓰는 것
- 여행은 `TripService.findMyTrip(userId, tripId)`로 찾고(없거나 남의 여행이면 `404 TRIP_NOT_FOUND`), 여행 요약 응답은 `TripService.toResponse`로 만든다. 지연 로딩이 있어 트랜잭션 안에서 부른다
- 국적·카테고리·지역은 `domain.meta.entity`의 enum, 장소는 `PlaceRepository`, 장소 요약 응답은 `domain.place.dto.PlaceSummary`를 쓴다
- 하루에 넣을 수 있는 장소 수에는 상한이 없다. 권장 수(`CandidateProperties.recommendedMinPerDay()`·`recommendedMaxPerDay()`)는 안내와 하루 자동 채우기·날짜별 고르게 나누기에만 쓴다

## 구현 규칙
- 경비 응답은 항목별 범위(최소~최대)와 근거 데이터 출처를 함께 내려준다
- 엔티티·API 필드·클래스 이름은 서비스 용어(Trip, TripDay, TripItem, Leg, Place)를 그대로 쓰고, 클래스에는 계층 접미사(`~Controller`·`~Service`·`~Repository`·`~Request`·`~Response`·`~Properties`)를 붙인다
- 장소 추천·검색 쿼리는 `place_classes.excluded = true`인 분류의 장소를 뺀다 (`PlaceSql.NOT_EXCLUDED`)
- 한글 이름순 정렬은 `ORDER BY name_ko COLLATE "C"`로 한다 (DB 기본 정렬은 가나다순이 아니다)

## 공통 기반 (`global` 패키지)
API를 만들 때 따로 만들지 말고 이것을 쓴다. 쓰는 법은 각 클래스 javadoc에 있다.
- 오류: `throw new ApiException(ErrorCode.X)`. 입력 검사 실패는 `FieldErrors`로 모아 한 번에 `400 INVALID_REQUEST`
- 성공 응답은 감싸지 않는다. 목록은 `@Valid PageQuery`로 받고 `PageResponse`로 준다
- 이름·주소 검색어는 `SearchText`(앞뒤 공백 빼기·길이 검사·ILIKE 패턴)
- 로그인 사용자는 `@LoginUserId Long userId`. 인증 필터는 요청 속성 `LoginUserIdArgumentResolver.REQUEST_ATTRIBUTE`에 사용자 ID만 넣는다
- 요청 언어는 `Language language`(`language.pick(ko, en)`)
- "오늘"·"지금"은 `Clock` 빈(`LocalDate.now(clock)`), 기록 시각 응답은 `SeoulTime.of`
- `created_at`·`updated_at`은 `@CreationTimestamp`·`@UpdateTimestamp`로 채운다. 예외: 겹친 요청에도 행이 하나여야 해서 네이티브 upsert(`ON CONFLICT DO NOTHING`)로 넣는 행은 SQL `now()`로 채운다 (찜하기 `FavoriteRepository.insertIfAbsent`)
- 설정값은 `koready.*`에 두고 그 도메인 `config` 패키지의 `@ConfigurationProperties` 레코드로 읽는다
- 정수 필드에 소수가 오면 `400`이다 (`accept-float-as-int=false`). 자동 구성 `RestClient`의 외부 API 응답에도 걸리므로 소수로 올 수 있는 값은 `double`·`BigDecimal`로 받는다

## 데이터 적재
- TourAPI: Open API → 배치 적재
- 한국관광 데이터랩 카드 소비 통계: CSV 수동 다운로드 → 배치 적재 (크롤링 금지)
- 교통 운임: 요금 규칙을 따로 적재하지 않는다. ODsay 대중교통 길찾기로 확정한 방문 순서의 연속 구간(Leg)만 조회해 이동시간·운임을 얻는다. 방문 순서를 정하는 데는 쓰지 않는다
- 마스터 데이터는 월 1회 배치, 사용자 일정은 실시간
- 적재 코드는 `loader` 패키지에 있고 `loader` 프로필로 켤 때만 돈다. JdbcTemplate 배치로 자연 키(`content_id` 등)에 upsert하고, 하위 테이블(운영시간·요금·인기도 신호)은 지우고 다시 넣어 다시 돌려도 결과가 같다. 원본·덤프 파일은 저장소에 올리지 않는다
- 운영시간·요금은 원문(`*_text_ko`)을 규칙으로 나누고, 확실히 읽히지 않으면 `UNKNOWN`으로 둔다. 인기도 신호 중 이름 매칭이 필요한 것은 원본 폴더의 매칭 결과 파일(`signals/*.json`)을 읽는다
