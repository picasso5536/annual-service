package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.domain.AuditLog;
import com.company.leave.audit.dto.AuditLogResponse;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 이벤트 로그 검색(AuditService.search): 기본은 최신순(같은 시각이면 id 역순), 오래된 순도 고를 수 있고, 한글 표시 이름을 붙여 돌려준다.
 * <p>검색어 해석은 AuditLogSearchTest(날짜·시각)·AuditLogSearchActorTest(사용자), 기록은 AuditServiceRecordTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("이벤트 로그 검색 정렬")
class AuditServiceSearchTest {

    @Mock private AuditLogRepository repository;

    private AuditService service;

    /** 가짜 저장소를 쓰는 이벤트 로그 서비스를 만든다. */
    @BeforeEach
    void setUp() {
        service = new AuditService(repository, mock(EmployeeRepository.class));
    }

    // 같은 시각 기록이 여럿이면 정렬이 흔들려 페이지를 넘길 때 기록이 빠지거나 겹친다. 화면이 보낸 정렬(actorName)은 쓰지 않는다.
    @Test
    @DisplayName("검색은 최신순이고 같은 시각이면 id 역순이며 한글 표시 이름을 붙인다")
    @SuppressWarnings("unchecked")
    void searchSortsNewestThenIdDescAndAddsKoreanLabels() {
        // given: 강제 취소 기록 하나가 검색됨
        AuditLog log = new AuditLog(7L, "김인사", "force_cancel", "leave-requests", "12", "사유: 일정 변경", true);
        ReflectionTestUtils.setField(log, "id", 99L);
        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(log)));

        // when: 이름순 정렬을 붙여 3쪽(30개씩) 검색
        Page<AuditLogResponse> page = service.search("강제", PageRequest.of(2, 30, Sort.by("actorName")));

        // then: 쪽·크기는 그대로, 정렬은 시각 역순 + id 역순, 응답에 한글 동작·대상 이름
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(2);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(30);
        assertThat(pageable.getValue().getSort())
                .isEqualTo(Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id")));
        AuditLogResponse r = page.getContent().get(0);
        assertThat(r.id()).isEqualTo(99L);
        assertThat(r.actionLabel()).isEqualTo("강제 취소");
        assertThat(r.entityLabel()).isEqualTo("휴가 신청");
    }

    // 한 쪽만 뒤집으면 "오래된 순" 1쪽이 사실은 최근 30개를 뒤집은 것이 된다. DB 정렬 자체를 바꿔야 한다.
    @Test
    @DisplayName("오래된 순을 고르면 전체 기록을 시간 오름차순으로 정렬한 뒤 페이지를 나눈다")
    @SuppressWarnings("unchecked")
    void oldestFirstSortsAllAscendingBeforePaging() {
        // given: 빈 검색 결과
        when(repository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        // when: 오래된 순으로 2쪽 검색
        service.search(null, PageRequest.of(1, 30), true);

        // then: DB 에 넘긴 정렬이 시각 오름차순 + id 오름차순
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(1);
        assertThat(pageable.getValue().getSort())
                .isEqualTo(Sort.by(Sort.Direction.ASC, "createdAt").and(Sort.by(Sort.Direction.ASC, "id")));
    }
}
