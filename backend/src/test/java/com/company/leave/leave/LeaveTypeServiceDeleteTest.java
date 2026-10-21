package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveTypeRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.repository.SpecialLeaveRuleRepository;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 휴가 종류 삭제. 서비스는 있는 종류인지만 확인하고 지운다.
 * 신청 이력이 있는 종류를 막는 것은 DB 참조 제약에 맡겨져 있어 단위 테스트로는 확인하지 않는다.
 *
 * <p>관리 화면(정책 › 휴가 종류)에서 종류를 지우는 경로다. 이력이 있는 종류는 지우기보다 "사용 안 함"으로 두는 것이 권장된다.
 * 테스트 추가 커밋 f14c640.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 종류 삭제")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveTypeServiceDeleteTest {

    @Mock private LeaveTypeRepository repository;
    @Mock private PolicyService policyService;
    @Mock private SpecialLeaveRuleRepository specialRules;

    private LeaveTypeService service;

    // 준비: 저장소·정책·경조사 규정을 가짜로 둔 휴가 종류 서비스
    @BeforeEach
    void setUp() {
        service = new LeaveTypeService(repository, policyService, specialRules);
    }

    // 찾은 종류 그 엔티티를 지워야 한다(다른 종류나 id 만으로 지우지 않는다).
    @Test
    void 있는_종류는_지운다() {
        // given: 4번 종류 '공가'가 있음
        LeaveType 공가 = new LeaveType("OFFICIAL", "공가", BigDecimal.ONE, true, DayPortion.FULL,
                false, false, "#64748b", 9);
        when(repository.findById(4L)).thenReturn(Optional.of(공가));

        // when: 4번 삭제
        service.delete(4L);

        // then: 공가가 삭제됨
        verify(repository).delete(공가);
    }

    // 없는 번호를 지우려 하면 조용히 넘어가지 않고 "휴가 종류 없음" 오류로 화면에 알려야 한다.
    @Test
    void 없는_종류는_지울_수_없다() {
        // given: 99번 종류는 없음
        when(repository.findById(99L)).thenReturn(Optional.empty());

        // when & then: LEAVE_TYPE_NOT_FOUND 오류
        assertThatThrownBy(() -> service.delete(99L))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_TYPE_NOT_FOUND));
        // then: 아무것도 지우지 않음
        verify(repository, never()).delete(any());
    }
}
