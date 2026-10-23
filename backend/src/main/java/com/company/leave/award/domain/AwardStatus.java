package com.company.leave.award.domain;

/**
 * 포상 기록 상태. 결재 대기 → 승인·반려·철회, 승인(지급은 처음부터 승인) → 회수.
 * 잔여에 더해져 있는 것은 승인(APPROVED)뿐이다.
 */
public enum AwardStatus {
    /** 결재 대기(직원 신청) */
    PENDING,
    /** 승인 또는 지급: 연차 기간 잔여에 일수가 더해져 있다 */
    APPROVED,
    /** 반려 */
    REJECTED,
    /** 결재 전에 본인이 철회 */
    WITHDRAWN,
    /** 승인·지급한 것을 인사관리자가 회수: 더한 일수를 뺐다 */
    REVOKED
}
