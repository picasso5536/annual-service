package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.leave.domain.LeaveRequestStatus;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

/**
 * 휴가 조회: 다른 직원의 연차 정보를 볼 수 있는 사람(인사관리자·시스템 관리자·상위 팀장)과 휴가 목록의 정렬·부서 읽기.
 * 조직(공통 준비 {@link LeaveDecisionFixture}): 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장).
 * 본사 ⊃ 경영지원팀(인사관리자), 영업팀(영업팀장), 총무팀(부서장 없음).
 * <p>근거: docs/policy/policy-overview.md 6장 "결재"(결재함·목록).
 */
@DisplayName("휴가 조회")
class LeaveRequestServiceLookupTest extends LeaveDecisionFixture {

    // 다른 직원의 연차 정보 조회 권한: 인사관리자·시스템 관리자와 상위 팀장은 되고, 관계없는 팀장은 안 된다.
    @Test
    @DisplayName("인사관리자 시스템 관리자 상위 팀장은 다른 직원의 연차 정보를 조회할 수 있다")
    void hrSystemAdminAndParentLeadCanViewOthersLeaveInfo() {
        // when & then: 인사관리자(경영지원팀) → 관계없는 부서의 파트원, 시스템 관리자 → 개발팀장,
        //              개발팀장 → 하위 파트장 조회는 통과, 영업팀장 → 파트원은 거부
        assertThatCode(() -> service.assertCanViewEmployeeData(hrAdmin.getId(), partMember.getId()))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.assertCanViewEmployeeData(systemAdmin.getId(), devLead.getId()))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.assertCanViewEmployeeData(devLead.getId(), partLead.getId()))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> service.assertCanViewEmployeeData(salesLead.getId(), partMember.getId()))
                .isInstanceOf(BusinessException.class);
    }

    // 휴가 목록은 신청한 때 최신순(b65c13a)이고, 검색어가 없으면 부서 이름 검색용 부서 전체 조회를 하지 않는다.
    @Test
    @DisplayName("휴가 목록은 신청한 때 최신순으로 찾고 검색어가 없으면 부서를 읽지 않는다")
    void leaveListIsNewestFirstAndSkipsDepartmentsWithoutKeyword() {
        // given: 조회 결과는 빈 페이지
        when(requestRepository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        // when: 인사관리자가 검색어 없이 승인 상태로 목록 조회
        service.search(hrAdmin.getId(), null, Set.of(LeaveRequestStatus.APPROVED), null, null, List.of(), 0, 20);

        // then: createdAt 내림차순 → id 내림차순으로 찾고, 부서 전체 조회는 없다
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(requestRepository).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getSort())
                .containsExactly(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
        verify(departmentRepository, never()).findAll();
    }
}
