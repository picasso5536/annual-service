package com.company.leave.absence.repository;

import java.time.LocalDate;

/**
 * 확정(승인)된 휴직의 직원과 기간만 담은 조회 결과. 사유(암호문)는 읽지 않는다.
 * 사용자 목록의 "휴직" 표시처럼 기간만 필요할 때 쓴다.
 */
public record ApprovedAbsenceSpan(Long employeeId, LocalDate startDate, LocalDate endDate) {
}
