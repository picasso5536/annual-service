package com.company.leave.employee.mailcc;

import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * employee_mail_cc(직원 → 참조로 받을 직원). 키 둘뿐인 표라 엔티티 없이 JdbcTemplate 으로 다룬다(V17).
 */
@Repository
public class MailCcRepository {

    private final JdbcTemplate jdbc;

    public MailCcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 이 직원이 고른 사람 ID(퇴사자 포함, 고른 순서). */
    public List<Long> findCcIds(Long employeeId) {
        return jdbc.queryForList(
                "SELECT cc_employee_id FROM employee_mail_cc WHERE employee_id = ? ORDER BY created_at, cc_employee_id",
                Long.class, employeeId);
    }

    /** 고른 사람을 통째로 바꾼다(호출하는 쪽 트랜잭션 안에서). */
    public void replace(Long employeeId, Collection<Long> ccIds) {
        jdbc.update("DELETE FROM employee_mail_cc WHERE employee_id = ?", employeeId);
        if (ccIds.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("INSERT INTO employee_mail_cc (employee_id, cc_employee_id) VALUES (?, ?)",
                ccIds.stream().map(cc -> new Object[] {employeeId, cc}).toList());
    }
}
