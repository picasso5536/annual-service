package com.company.leave.award.domain;

/** 포상 기록이 생긴 길: 직원 신청(결재를 거침) 또는 인사관리자 지급(신청 없이 바로). */
public enum AwardKind {
    REQUEST,
    GRANT
}
