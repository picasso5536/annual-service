package com.company.leave.audit;

import com.company.leave.audit.domain.AuditLog;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long>, JpaSpecificationExecutor<AuditLog> {

    /** 가장 오래된 기록 시각(created_at 인덱스로 한 줄만 읽는다). 기록이 없으면 null */
    @Query("select min(a.createdAt) from AuditLog a")
    Instant findOldestCreatedAt();
}
