package com.company.leave.absence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceMaxUnit;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.dto.AbsenceTypeDtos;
import com.company.leave.absence.repository.AbsenceTypeRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴직 종류 관리({@link AbsenceTypeService}, 관리 › 휴직 관리 › 휴직 종류).
 * <p>지키는 규칙: 이름은 앞뒤 공백을 빼고 1~60자이며 겹치지 않는다, 최대 기간(한 번 신청의 상한)은 숫자와 단위를 함께
 * 두거나 함께 비운다(비우면 한 번에 10년), 일은 1~3650·개월은 1~120(10년, 2026-11-20 사용자 결정(점검 L1): 모두 10년), 쓰인 종류도 지울 수 있다(기록은 스냅샷).
 * <p>근거: docs/decisions/2026-11-17-leave-of-absence.md 결정 2, "저장 방식"(V38).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴직 종류 관리")
class AbsenceTypeServiceTest {

    @Mock
    private AbsenceTypeRepository repository;

    private AbsenceTypeService service;
    private AbsenceType parental;

    /** 이미 있는 종류: 육아휴직(id 1, 법정, 출근 인정, 18개월) */
    @BeforeEach
    void setUp() {
        service = new AbsenceTypeService(repository);
        parental = type(1L, "육아휴직", AbsenceCategory.STATUTORY, true, 18, AbsenceMaxUnit.MONTHS, false, 0);
        lenient().when(repository.findById(1L)).thenReturn(Optional.of(parental));
        lenient().when(repository.findByName("육아휴직")).thenReturn(Optional.of(parental));
    }

    // 최대 기간을 비우면 "제한 없음"이다(업무상 재해 휴직·약정 휴직). 새 종류는 목록 맨 뒤에 붙는다.
    @Test
    @DisplayName("최대 기간 없이 추가하면 제한 없음으로 맨 뒤에 넣는다")
    void createsWithoutMaxAtEnd() {
        // given: 지금 마지막 순서 3
        when(repository.maxSortOrder()).thenReturn(3);
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // when: " 개인 질병 휴직 "(약정, 비율 차감, 최대 기간 없음, 사유 필수) 추가
        AbsenceTypeDtos.Item item = service.create(request(" 개인 질병 휴직 ", AbsenceCategory.CONTRACTUAL, false,
                null, null, true));

        // then: 공백을 뺀 이름, 최대 기간 없음, 사유 필수, 순서 4
        assertThat(item.name()).isEqualTo("개인 질병 휴직");
        assertThat(item.maxAmount()).isNull();
        assertThat(item.maxUnit()).isNull();
        assertThat(item.reasonRequired()).isTrue();
        assertThat(item.countsAsAttendance()).isFalse();
        assertThat(item.sortOrder()).isEqualTo(4);
    }

    // 앞뒤 공백만 다른 이름도 같은 이름이다. 공백을 빼지 않고 비교하면 "육아휴직 "이 따로 생겨 신청 화면에 둘이 보인다.
    @Test
    @DisplayName("앞뒤 공백만 다른 같은 이름은 추가할 수 없다")
    void rejectsDuplicateNameIgnoringSurroundingSpaces() {
        // when & then: " 육아휴직 " 추가는 409
        assertThatThrownBy(() -> service.create(request(" 육아휴직 ", AbsenceCategory.STATUTORY, true, null, null, false)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
        verify(repository, never()).save(any());
    }

    // 공백뿐인 이름은 @NotBlank 를 지나 서비스까지 올 수 있고(전각 공백 등), 61자 이름은 DB 칸(60자)에서 500 이 된다.
    @Test
    @DisplayName("빈 이름과 61자 이름은 거절한다")
    void rejectsBlankAnd61CharName() {
        // when & then: 공백뿐인 이름은 400
        assertThatThrownBy(() -> service.create(request("   ", AbsenceCategory.STATUTORY, true, null, null, false)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("이름을 입력")
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);
        // when & then: 61자 이름은 400
        assertThatThrownBy(() -> service.create(request("가".repeat(61), AbsenceCategory.STATUTORY, true, null, null,
                false)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("60자")
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);
        verify(repository, never()).save(any());
    }

    // 숫자만 있거나 단위만 있으면 "18일인지 18개월인지" 알 수 없다. DB 도 둘 다 있거나 둘 다 없어야 받는다.
    @Test
    @DisplayName("최대 기간은 숫자와 단위 중 하나만 있으면 거절한다")
    void rejectsAmountWithoutUnitAndUnitWithoutAmount() {
        // when & then: 숫자만(18)은 400
        assertThatThrownBy(() -> service.create(request("특별 휴직", AbsenceCategory.CONTRACTUAL, false, 18, null, false)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("함께")
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);
        // when & then: 단위만(개월)은 400
        assertThatThrownBy(() -> service.create(request("특별 휴직", AbsenceCategory.CONTRACTUAL, false, null,
                AbsenceMaxUnit.MONTHS, false)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);
    }

    // 범위 경계: 일은 1~3650, 개월은 1~120(10년, 2026-11-20 사용자 결정(점검 L1): 모두 10년). 0일이면 신청 자체가
    // 불가능하고, 10년을 넘는 값은 한 건 절대 상한에 걸려 쓸 수 없는 설정이 된다. DB 제약(V38)도 3650 까지다.
    @Test
    @DisplayName("0일·3651일·121개월은 거절하고 3650일·120개월은 받는다")
    void rejectsOutOfRangeAmountsAndAcceptsBoundaries() {
        // when & then: 0일, 3651일, 121개월은 400
        for (AbsenceTypeDtos.Request bad : List.of(
                request("특별 휴직", AbsenceCategory.CONTRACTUAL, false, 0, AbsenceMaxUnit.DAYS, false),
                request("특별 휴직", AbsenceCategory.CONTRACTUAL, false, 3651, AbsenceMaxUnit.DAYS, false),
                request("특별 휴직", AbsenceCategory.CONTRACTUAL, false, 121, AbsenceMaxUnit.MONTHS, false))) {
            assertThatThrownBy(() -> service.create(bad))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("사이로")
                    .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);
        }
        verify(repository, never()).save(any());

        // given: 저장은 그대로 돌려준다
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        // when: 상한 값 3650일, 120개월 추가
        AbsenceTypeDtos.Item days = service.create(request("긴 휴직", AbsenceCategory.CONTRACTUAL, false, 3650,
                AbsenceMaxUnit.DAYS, false));
        AbsenceTypeDtos.Item months = service.create(request("더 긴 휴직", AbsenceCategory.CONTRACTUAL, false, 120,
                AbsenceMaxUnit.MONTHS, false));
        // then: 둘 다 저장된다
        assertThat(days.maxAmount()).isEqualTo(3650);
        assertThat(months.maxAmount()).isEqualTo(120);
    }

    // 수정은 모든 칸을 바꾼다. 같은 종류가 자기 이름을 그대로 쓰는 것은 겹침이 아니다.
    @Test
    @DisplayName("수정하면 모든 칸이 바뀌고 자기 이름은 겹침이 아니다")
    void updateChangesAllFieldsAndOwnNameIsNotDuplicate() {
        // when: 육아휴직을 약정·비율 차감·12개월·사유 필수로 바꾼다(이름은 그대로)
        AbsenceTypeDtos.Item item = service.update(1L, request("육아휴직", AbsenceCategory.CONTRACTUAL, false, 12,
                AbsenceMaxUnit.MONTHS, true));

        // then: 이름 그대로, 나머지 칸은 새 값
        assertThat(item.name()).isEqualTo("육아휴직");
        assertThat(item.category()).isEqualTo(AbsenceCategory.CONTRACTUAL);
        assertThat(item.countsAsAttendance()).isFalse();
        assertThat(item.maxAmount()).isEqualTo(12);
        assertThat(item.reasonRequired()).isTrue();
    }

    // 다른 종류의 이름으로 바꾸면 겹친다. 최대 기간을 비우면 "제한 없음"으로 바뀐다.
    @Test
    @DisplayName("다른 종류의 이름으로는 바꿀 수 없고 최대 기간을 비우면 제한 없음이 된다")
    void updateRejectsOtherTypesNameAndClearsMax() {
        // given: 가족돌봄휴직(id 2, 90일)
        AbsenceType family = type(2L, "가족돌봄휴직", AbsenceCategory.STATUTORY, false, 90, AbsenceMaxUnit.DAYS, false, 2);
        when(repository.findById(2L)).thenReturn(Optional.of(family));

        // when & then: 이름을 "육아휴직"으로 바꾸면 409
        assertThatThrownBy(() -> service.update(2L, request("육아휴직", AbsenceCategory.STATUTORY, false, 90,
                AbsenceMaxUnit.DAYS, false)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);

        // when: 이름은 그대로 두고 최대 기간을 비운다
        AbsenceTypeDtos.Item item = service.update(2L, request("가족돌봄휴직", AbsenceCategory.STATUTORY, false, null,
                null, false));

        // then: 제한 없음
        assertThat(item.maxAmount()).isNull();
        assertThat(item.maxUnit()).isNull();
    }

    // 휴직 기록은 이름·구분·연차 계산을 스냅샷으로 남기므로 쓰인 종류도 지울 수 있다(직급과 달리 "쓰는 사람" 확인이 없다).
    @Test
    @DisplayName("지우기는 쓰인 종류도 지우고 없는 종류는 404")
    void deletesTypeAndMissingTypeIs404() {
        // when: 육아휴직 지우기
        service.delete(1L);

        // then: 지웠다
        verify(repository).delete(parental);
        // when & then: 없는 종류는 404
        assertThatThrownBy(() -> service.delete(99L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    // 순서는 전체 목록을 한 번에 받는다. 다른 관리자가 그 사이 종류를 더했으면 빠진 id 가 생기므로 거절해야 순서가 꼬이지 않는다.
    @Test
    @DisplayName("순서 바꾸기는 모든 종류를 받아야 하고 빠지면 거절한다")
    void reorderRequiresAllTypes() {
        // given: 종류 두 개(육아휴직 1, 가족돌봄휴직 2)
        AbsenceType family = type(2L, "가족돌봄휴직", AbsenceCategory.STATUTORY, false, 90, AbsenceMaxUnit.DAYS, false, 1);
        when(repository.findAll()).thenReturn(List.of(parental, family));

        // when & then: 하나만 보내면 400
        assertThatThrownBy(() -> service.reorder(new AbsenceTypeDtos.Order(List.of(2L))))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);

        // given: 바꾼 뒤 목록
        when(repository.findAllByOrderBySortOrderAscIdAsc()).thenReturn(List.of(family, parental));
        // when: 2, 1 순서로
        service.reorder(new AbsenceTypeDtos.Order(List.of(2L, 1L)));
        // then: 가족돌봄휴직 0, 육아휴직 1
        assertThat(family.getSortOrder()).isZero();
        assertThat(parental.getSortOrder()).isEqualTo(1);
    }

    private static AbsenceTypeDtos.Request request(String name, AbsenceCategory category, boolean countsAsAttendance,
                                                   Integer maxAmount, AbsenceMaxUnit maxUnit, boolean reasonRequired) {
        return new AbsenceTypeDtos.Request(name, category, countsAsAttendance, maxAmount, maxUnit, reasonRequired);
    }

    private static AbsenceType type(Long id, String name, AbsenceCategory category, boolean countsAsAttendance,
                                    Integer maxAmount, AbsenceMaxUnit maxUnit, boolean reasonRequired, int sortOrder) {
        AbsenceType t = new AbsenceType(name, category, countsAsAttendance, maxAmount, maxUnit, reasonRequired, sortOrder);
        ReflectionTestUtils.setField(t, "id", id);
        return t;
    }
}
