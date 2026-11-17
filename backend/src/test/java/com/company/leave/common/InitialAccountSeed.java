package com.company.leave.common;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 마이그레이션 V1 이 넣는 처음 데이터(관리 전용 계정 admin, 최상위 부서 "전체")를 다루는 테스트 도구(2026-11-12).
 * <p>V1 에 INSERT 를 넣은 뒤로 빈 DB 에 Flyway 를 올리면 직원 1번(admin)과 부서 1번(전체)이 생긴다. 예전 운영 DB 를
 * 흉내 내어 직원·부서를 번호까지 직접 넣는 마이그레이션 테스트는 이 줄들과 번호·아이디가 겹치므로 먼저 지운다.
 */
public final class InitialAccountSeed {

    private InitialAccountSeed() {
    }

    /**
     * V1 이 넣은 직원과 부서를 지운다. 어느 마이그레이션 버전에서 불러도 된다: 직원을 지우면 권한 줄(employee_roles,
     * V20 부터 권한 매핑 표)은 함께 지워지고 부서의 부서장 칸은 비워진다. 그 뒤 하나뿐인 부서를 지운다.
     */
    public static void remove(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM employees");
        jdbc.update("DELETE FROM departments");
    }
}
