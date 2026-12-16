package com.tukorea.gdgoc.koready.domain.place.repository;

import com.tukorea.gdgoc.koready.domain.place.entity.Place;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PlaceRepository extends JpaRepository<Place, Long> {

	/** 주어진 장소 중 그 여행 기간의 후보 범위({@link PlaceSql#CANDIDATE_SCOPE})에 드는 장소의 ID. 없는 ID는 빠진다 */
	@Query(value = "SELECT p.id FROM places p WHERE p.id IN (:placeIds) AND " + PlaceSql.CANDIDATE_SCOPE,
			nativeQuery = true)
	List<Long> findCandidateIds(Collection<Long> placeIds, LocalDate startDate, LocalDate endDate);

	/**
	 * 주어진 위치들 중 하나에서 {@code distanceM} 안에 있는 식사용 음식점(카페·주점 제외). 영업시간을 확인할 수 없는 곳은 뺀다.
	 *
	 * @param points 위치들의 WKT ({@code MULTIPOINT}, 경도 위도)
	 */
	@Query(value = "SELECT p.* FROM places p WHERE p.active AND p.class2_code IN ('FD01', 'FD02', 'FD03') "
			+ "AND p.hours_type <> 'UNKNOWN' AND " + PlaceSql.NOT_EXCLUDED
			+ " AND ST_DWithin(p.location, ST_GeogFromText(:points), :distanceM)", nativeQuery = true)
	List<Place> findRestaurantsNear(String points, int distanceM);
}
