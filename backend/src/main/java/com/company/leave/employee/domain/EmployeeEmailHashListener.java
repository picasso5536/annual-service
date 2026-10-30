package com.company.leave.employee.domain;

import com.company.leave.common.crypto.BlindIndex;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;

/**
 * 이메일 지문 채우기 = JPA 엔티티 리스너다. 직원을 처음 저장할 때와 수정해 저장할 때 바로 전에 이메일로 지문(email_hash)을 다시 만든다.
 * 이메일을 바꾸는 곳(생성·{@link Employee#changeEmail})이 지문을 잊어도 어긋나지 않게 한 군데서 한다.
 * Hibernate 는 {@code @PreUpdate} 에서 바꾼 값도 UPDATE 에 넣는다(DefaultFlushEntityEventListener 가 다시 읽는다).
 * Spring 이 만들어 주므로(Spring Boot 가 Hibernate 에 Spring 빈 컨테이너를 넘긴다) 생성자로 {@link BlindIndex} 를 받는다.
 */
public class EmployeeEmailHashListener {

    private final BlindIndex blindIndex;

    public EmployeeEmailHashListener(BlindIndex blindIndex) {
        this.blindIndex = blindIndex;
    }

    @PrePersist
    @PreUpdate
    void fill(Employee employee) {
        employee.refreshEmailHash(blindIndex.email(employee.getEmail()));
    }
}
