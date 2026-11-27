package com.company.leave.audit;

import com.company.leave.audit.domain.AuditLog;
import com.company.leave.audit.dto.AuditLogResponse;
import com.company.leave.common.search.SearchKeywords;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.employee.repository.EmployeeText;
import com.company.leave.security.SecurityUtils;
import com.company.leave.security.UserPrincipal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditLogRepository auditLogRepository;
    private final EmployeeRepository employeeRepository;
    /** 조회 기간의 "오늘"(한국 날짜). 테스트는 고정 시계를 넣는다 */
    private final Clock clock;
    /**
     * 기록 한 건을 저장하는 별도 트랜잭션(REQUIRES_NEW). 부르는 쪽 트랜잭션과 따로 커밋해 실패 이벤트도 남고, 기록 저장이
     * 실패해도 부르는 쪽 트랜잭션은 rollback-only 가 되지 않는다. {@link #saveSafely} 참고
     */
    private final TransactionOperations writeTx;

    @Autowired
    public AuditService(AuditLogRepository auditLogRepository, EmployeeRepository employeeRepository,
                        PlatformTransactionManager transactionManager) {
        this(auditLogRepository, employeeRepository, Clock.system(AuditLogPeriod.ZONE), requiresNew(transactionManager));
    }

    /** 테스트용: 트랜잭션 없이 저장소를 바로 부른다 */
    AuditService(AuditLogRepository auditLogRepository, EmployeeRepository employeeRepository) {
        this(auditLogRepository, employeeRepository, Clock.system(AuditLogPeriod.ZONE));
    }

    /** 테스트용: 고정 시계, 트랜잭션 없음 */
    AuditService(AuditLogRepository auditLogRepository, EmployeeRepository employeeRepository, Clock clock) {
        this(auditLogRepository, employeeRepository, clock, TransactionOperations.withoutTransaction());
    }

    AuditService(AuditLogRepository auditLogRepository, EmployeeRepository employeeRepository, Clock clock,
                 TransactionOperations writeTx) {
        this.auditLogRepository = auditLogRepository;
        this.employeeRepository = employeeRepository;
        this.clock = clock;
        this.writeTx = writeTx;
    }

    private static TransactionOperations requiresNew(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /**
     * 현재 인증 사용자를 actor로 감사 로그를 기록.
     * 실패 이벤트도 남길 수 있도록 별도 트랜잭션(REQUIRES_NEW)으로 커밋한다. 저장이 실패해도 던지지 않는다({@link #saveSafely}).
     *
     * @return 저장했으면 true(요청 줄을 대신하는 서비스 줄은 true 일 때만 대신한다고 표시한다)
     */
    public boolean record(String action, String entityType, String entityId,
                       String detail, boolean success) {
        Long actorId = null;
        String actorName = "SYSTEM";
        try {
            UserPrincipal principal = SecurityUtils.currentPrincipal();
            actorId = principal.getId();
            actorName = principal.getName();
        } catch (RuntimeException ignored) {
            // 인증 컨텍스트가 없는 경우(배치/로그인 이전) SYSTEM 으로 기록
        }
        return saveSafely(actorId, actorName, action, entityType, entityId, detail, success);
    }

    /** actor를 명시적으로 지정해 기록 (예: 로그인 성공/실패). 저장이 실패해도 던지지 않는다({@link #saveSafely}). 저장했으면 true */
    public boolean record(Long actorId, String actorName, String action, String entityType,
                       String entityId, String detail, boolean success) {
        return saveSafely(actorId, actorName, action, entityType, entityId, detail, success);
    }

    /**
     * 별도 트랜잭션으로 저장하고, 저장·커밋이 실패해도 부르는 쪽으로 던지지 않는다(2026-11-23 정적 점검 L1, 사용자 결정:
     * 기록이 실패해도 요청은 그대로 진행). 예전에는 던졌고, 올해 이벤트 로그 칸(V39 연도별 칸, DEFAULT 칸 없음)이 없으면
     * "로그인 성공" 기록이 실패해 로그인 자체가 500 이 됐다.
     * <p>트랜잭션 경계 밖에서 잡는다: 트랜잭션 안에서 저장소 예외를 잡고 넘기면 그 트랜잭션이 rollback-only 로 남아 커밋 때
     * UnexpectedRollbackException 이 난다. 커밋 때 나는 예외도 여기서 잡힌다.
     * <p>서버 로그에는 동작·대상 종류와 예외 클래스 이름만 남긴다. 처리자 이름·상세(개인정보)와 예외 원문(SQL·표 이름)은 넣지 않는다.
     */
    private boolean saveSafely(Long actorId, String actorName, String action, String entityType,
                            String entityId, String detail, boolean success) {
        try {
            writeTx.executeWithoutResult(status ->
                    save(actorId, actorName, action, entityType, entityId, detail, success));
            return true;
        } catch (RuntimeException ex) {
            log.warn("[이벤트 로그] 기록을 저장하지 못했습니다(요청은 그대로 진행): 동작={}, 대상={}, 오류={}",
                    fit(action, AuditLog.ACTION_LENGTH, ""), fit(entityType, AuditLog.ENTITY_TYPE_LENGTH, ""),
                    ex.getClass().getName());
            return false;
        }
    }

    /**
     * 모든 기록이 지나는 한 곳. 칸 길이에 맞춰 자르고 PostgreSQL 이 받지 않는 NUL 문자를 지운다.
     * 넘치는 값을 그대로 넣으면 INSERT 가 실패해 기록이 통째로 사라졌다(예: 0 을 70개 붙인 직원 번호,
     * 1000자가 넘는 내보내기 조회 조건). 요청은 성공하는데 이벤트 로그에 남지 않는 길이 됐다(2026-10-14 점검 M4).
     */
    private void save(Long actorId, String actorName, String action, String entityType,
                      String entityId, String detail, boolean success) {
        auditLogRepository.save(new AuditLog(actorId,
                fit(actorName, AuditLog.ACTOR_NAME_LENGTH, ""),
                fit(action, AuditLog.ACTION_LENGTH, ""),
                fit(entityType, AuditLog.ENTITY_TYPE_LENGTH, ""),
                fit(entityId, AuditLog.ENTITY_ID_LENGTH, ""),
                fit(detail, AuditLog.DETAIL_LENGTH, TRUNCATED_MARK),
                success));
    }

    /** 상세가 잘렸을 때 끝에 붙이는 표시 */
    static final String TRUNCATED_MARK = "…(잘림)";

    /**
     * max 글자 이하로 맞춘다. 넘치면 잘라 mark 를 붙이되 붙인 결과도 max 이하. NUL 문자는 지운다.
     * 자르는 자리가 두 칸짜리 문자(이모지 등)의 가운데면 그 문자 앞에서 자른다.
     */
    static String fit(String value, int max, String mark) {
        if (value == null) {
            return null;
        }
        String clean = value.indexOf('\0') >= 0 ? value.replace("\0", "") : value;
        if (clean.length() <= max) {
            return clean;
        }
        int end = max - mark.length();
        if (Character.isHighSurrogate(clean.charAt(end - 1))) {
            end--;
        }
        return clean.substring(0, end) + mark;
    }

    /**
     * 최근 6개월 이벤트 로그 검색(최신순). 시간·사용자·동작·대상·결과로 찾는다({@link AuditLogSearch}). 상세는 암호문이라 찾지 않는다.
     * 공백으로 나눈 단어는 모두 맞아야 한다(예: "QA 로그인").
     */
    @Transactional(readOnly = true)
    public Page<AuditLogResponse> search(String keyword, Pageable pageable) {
        return search(keyword, null, null, pageable, false);
    }

    /**
     * 기간 안의 이벤트 로그 검색. 기간은 {@link AuditLogPeriod#resolve} 로 정하고 검사한다(값이 없으면 최근 6개월, 한 번에 1년까지).
     * 시간 순서는 불러온 페이지 안이 아니라 기간 안 전체 기록에서 정한다(2026-10-21 사용자 요청):
     * oldestFirst 면 오래된 순, 아니면 최신순으로 정렬한 뒤 페이지를 나눈다. 같은 시각은 id 로 같은 방향.
     *
     * @param from 시작일(한국 날짜, 포함). 없으면 종료일 기준 6개월
     * @param to   종료일(한국 날짜, 포함). 없으면 오늘
     */
    @Transactional(readOnly = true)
    public Page<AuditLogResponse> search(String keyword, LocalDate from, LocalDate to, Pageable pageable,
                                         boolean oldestFirst) {
        AuditLogPeriod period = AuditLogPeriod.resolve(from, to, LocalDate.now(clock));
        Sort.Direction dir = oldestFirst ? Sort.Direction.ASC : Sort.Direction.DESC;
        Pageable ordered = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(dir, "createdAt").and(Sort.by(dir, "id")));
        List<EmployeeText> employees = SearchKeywords.tokens(keyword).isEmpty() ? List.of()
                : employeeRepository.findAllTexts();
        return auditLogRepository.findAll(AuditLogSearch.of(keyword, employees, period), ordered)
                .map(AuditLogResponse::from);
    }

    /**
     * 기록이 있는 연도 목록(최신 연도 먼저). 가장 오래된 기록의 한국 연도부터 올해까지이고, 기록이 없으면 올해 하나다.
     * 화면의 연도 고르기가 쓴다(고르면 그해 1월 1일 ~ 12월 31일을 조회 기간에 채운다).
     * 가장 오래된 기록만 보므로 중간에 기록이 없는 해도 목록에 들어간다.
     */
    @Transactional(readOnly = true)
    public List<Integer> years() {
        int thisYear = LocalDate.now(clock).getYear();
        Instant oldest = auditLogRepository.findOldestCreatedAt();
        int first = oldest == null ? thisYear
                : Math.max(AuditLogSearch.MIN_YEAR, Math.min(thisYear, oldest.atZone(AuditLogPeriod.ZONE).getYear()));
        List<Integer> years = new ArrayList<>();
        for (int year = thisYear; year >= first; year--) {
            years.add(year);
        }
        return years;
    }
}
