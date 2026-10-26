package com.company.leave.award.repository;

import com.company.leave.award.domain.AwardItem;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AwardItemRepository extends JpaRepository<AwardItem, Long> {

    /** 화면 순서: 정렬 순서, 같으면 만든 순 */
    List<AwardItem> findAllByOrderBySortOrderAscIdAsc();
}
