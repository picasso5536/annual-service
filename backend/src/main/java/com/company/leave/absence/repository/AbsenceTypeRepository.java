package com.company.leave.absence.repository;

import com.company.leave.absence.domain.AbsenceType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface AbsenceTypeRepository extends JpaRepository<AbsenceType, Long> {

    /** 화면 순서: 정렬 순서, 같으면 만든 순 */
    List<AbsenceType> findAllByOrderBySortOrderAscIdAsc();

    Optional<AbsenceType> findByName(String name);

    /** 맨 뒤 순서(없으면 -1) */
    @Query("select coalesce(max(t.sortOrder), -1) from AbsenceType t")
    int maxSortOrder();
}
