package com.company.leave.position;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PositionRepository extends JpaRepository<Position, Long> {

    /** 목록 순서대로(같으면 이름순) */
    List<Position> findAllByOrderBySortOrderAscNameAsc();

    Optional<Position> findByName(String name);

    boolean existsByName(String name);

    /** 맨 뒤 순서(없으면 -1) */
    @Query("select coalesce(max(p.sortOrder), -1) from Position p")
    int maxSortOrder();

    /** 직급마다 쓰는 사용자 수(퇴사자 포함): [직급 id, 수] */
    @Query("select e.position.id, count(e) from Employee e where e.position is not null group by e.position.id")
    List<Object[]> countEmployeesByPosition();

    /** 이 직급을 쓰는 사용자 수(퇴사자 포함) */
    @Query("select count(e) from Employee e where e.position.id = :id")
    long countEmployees(@Param("id") Long id);
}
