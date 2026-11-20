package com.company.leave.position;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
 * 직급 목록 관리({@link PositionService}, 시스템 관리 › 직급).
 * <p>지키는 규칙: 이름은 앞뒤 공백을 빼고 겹치지 않는다, 쓰는 사용자(퇴사자 포함)가 있는 직급은 지울 수 없다,
 * 이름 바꾸기는 쓰는 사람에게 그대로 반영된다(사용자는 직급 id 로 연결), 순서는 전체 목록을 한 번에 받는다.
 * <p>근거: docs/decisions/2026-10-27-positions.md, docs/policy/policy-overview.md 14장(직급).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("직급 목록")
class PositionServiceTest {

    @Mock
    private PositionRepository positions;

    private PositionService service;
    private Position staff;
    private Position assistantManager;

    /** 직급 두 개: 사원(id 1, 순서 0), 대리(id 2, 순서 1) */
    @BeforeEach
    void setUp() {
        service = new PositionService(positions);
        staff = position(1L, "사원", 0);
        assistantManager = position(2L, "대리", 1);
        lenient().when(positions.findById(1L)).thenReturn(Optional.of(staff));
        lenient().when(positions.findById(2L)).thenReturn(Optional.of(assistantManager));
    }

    // 화면이 지우기 버튼을 막고 "N명"을 보여 주려면 직급마다 쓰는 사람 수가 필요하다. 아무도 안 쓰면 0 이다.
    @Test
    @DisplayName("목록은 순서대로 쓰는 사용자 수와 함께 준다")
    void listsInOrderWithUserCounts() {
        // given: 사원 3명, 대리는 아무도 안 씀
        when(positions.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(staff, assistantManager));
        when(positions.countEmployeesByPosition()).thenReturn(List.<Object[]>of(new Object[] {1L, 3L}));

        // when: 목록
        List<PositionDtos.Item> items = service.list();

        // then: 사원 3명, 대리 0명
        assertThat(items).extracting(PositionDtos.Item::name, PositionDtos.Item::employeeCount)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("사원", 3L),
                        org.assertj.core.groups.Tuple.tuple("대리", 0L));
    }

    // 새 직급은 맨 뒤에 붙는다. 앞뒤 공백은 빼고 저장해야 엑셀 가져오기(이름으로 찾기)와 맞는다.
    @Test
    @DisplayName("추가하면 공백을 빼고 맨 뒤에 넣는다")
    void addTrimsAndAppendsAtEnd() {
        // given: 지금 마지막 순서 1
        when(positions.existsByName("과장")).thenReturn(false);
        when(positions.maxSortOrder()).thenReturn(1);
        when(positions.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // when: " 과장 " 추가
        PositionDtos.Item item = service.create(new PositionDtos.Request(" 과장 "));

        // then: 이름 "과장", 순서 2
        assertThat(item.name()).isEqualTo("과장");
        assertThat(item.sortOrder()).isEqualTo(2);
    }

    // 같은 이름이 둘이면 사용자 관리에서 고를 때와 엑셀 가져오기에서 어느 것인지 알 수 없다.
    @Test
    @DisplayName("이미 있는 이름은 추가할 수 없다")
    void cannotAddDuplicateName() {
        // given: "대리"가 이미 있음
        when(positions.existsByName("대리")).thenReturn(true);

        // when & then: 409 안내
        assertThatThrownBy(() -> service.create(new PositionDtos.Request("대리")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("'대리' 직급이 이미 있습니다")
                .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
        verify(positions, never()).save(any());
    }

    // 이름 바꾸기는 다른 직급과 겹치면 안 되지만, 자기 이름 그대로 저장(대소문자·공백만 고침)은 막지 않는다.
    @Test
    @DisplayName("이름 바꾸기는 다른 직급과 겹치면 막고 자기 이름은 허용한다")
    void renameBlocksDuplicateButAllowsOwnName() {
        // given: "대리"는 2번 직급
        when(positions.findByName("대리")).thenReturn(Optional.of(assistantManager));

        // when & then: 사원(1번)을 "대리"로 바꾸면 409
        assertThatThrownBy(() -> service.rename(1L, new PositionDtos.Request("대리")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("'대리' 직급이 이미 있습니다");

        // when: 대리(2번)를 " 대리 "로 저장
        service.rename(2L, new PositionDtos.Request(" 대리 "));

        // then: 그대로 "대리"
        assertThat(assistantManager.getName()).isEqualTo("대리");
    }

    // 사용자는 직급 id 로 연결되므로 이름을 바꾸면 쓰는 사람 모두에게 새 이름이 보인다(2026-10-27 사용자 결정).
    @Test
    @DisplayName("이름을 바꾸면 같은 직급 객체의 이름이 바뀐다")
    void renameUpdatesSamePositionEntity() {
        // given: "사원"을 쓰는 사람 4명
        when(positions.findByName("스태프")).thenReturn(Optional.empty());
        when(positions.countEmployees(1L)).thenReturn(4L);

        // when: "스태프"로 바꾸기
        PositionDtos.Item item = service.rename(1L, new PositionDtos.Request("스태프"));

        // then: 이름이 바뀌고 쓰는 사람 수도 함께 돌려준다
        assertThat(staff.getName()).isEqualTo("스태프");
        assertThat(item.employeeCount()).isEqualTo(4L);
    }

    // 쓰는 사람이 있는 직급을 지우면 그 사람들의 직급이 사라진다. 퇴사자도 기록에 직급이 남아 있어 함께 센다
    // (2026-10-27 사용자 결정: 지우기를 막고 몇 명인지 알린다).
    @Test
    @DisplayName("쓰는 사용자가 있는 직급은 지울 수 없다")
    void cannotDeletePositionInUse() {
        // given: "사원"을 쓰는 사람 3명(퇴사자 포함)
        when(positions.countEmployees(1L)).thenReturn(3L);

        // when & then: 409, 인원 안내
        assertThatThrownBy(() -> service.delete(1L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("'사원' 직급을 쓰는 사용자가 3명 있어 지울 수 없습니다")
                .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
        verify(positions, never()).delete(any());
    }

    // 아무도 안 쓰는 직급은 지운다.
    @Test
    @DisplayName("아무도 안 쓰는 직급은 지운다")
    void deletesUnusedPosition() {
        // given: "대리"를 쓰는 사람 없음
        when(positions.countEmployees(2L)).thenReturn(0L);

        // when: 지우기
        service.delete(2L);

        // then: 지웠다
        verify(positions).delete(assistantManager);
    }

    // 다른 사람이 그 사이 직급을 추가·삭제했으면 보낸 순서가 전체 목록과 맞지 않는다. 일부만 바꾸지 않고 거절한다.
    @Test
    @DisplayName("순서는 모든 직급을 받아 새로 매기고 목록과 다르면 거절한다")
    void reorderRequiresAllPositionsOrRejects() {
        // given: 직급 두 개
        when(positions.findAll()).thenReturn(List.of(staff, assistantManager));
        when(positions.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(assistantManager, staff));
        when(positions.countEmployeesByPosition()).thenReturn(List.of());

        // when & then: 하나만 보내면 400
        assertThatThrownBy(() -> service.reorder(new PositionDtos.Order(List.of(2L))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("직급 목록이 바뀌었습니다");

        // when: 대리, 사원 순서로
        service.reorder(new PositionDtos.Order(List.of(2L, 1L)));

        // then: 대리 0, 사원 1
        assertThat(assistantManager.getSortOrder()).isZero();
        assertThat(staff.getSortOrder()).isEqualTo(1);
    }

    private static Position position(Long id, String name, int sortOrder) {
        Position p = new Position(name, sortOrder);
        ReflectionTestUtils.setField(p, "id", id);
        return p;
    }
}
