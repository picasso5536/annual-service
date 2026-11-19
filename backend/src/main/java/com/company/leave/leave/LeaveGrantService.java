package com.company.leave.leave;

import com.company.leave.batch.JobRunRecorder;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.repository.LeaveBalanceRepository;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연차 부여 엔진. 정책과 근속에 따라 연차 기간별 잔액을 계산·부여한다.
 * 연차 기간은 {@link LeavePeriodCalculator}(입사일 기준이면 입사 기념일부터 1년).
 * 매일 배치가 직원마다 지금 기간을 부여하고, 기념일이 지나 새 기간이 시작되면 지난 기간에 남은 연차는 소멸하고
 * 당겨쓴 연차(마이너스)는 새 기간에서 갚는다. 남은 연차를 다음 기간으로 넘기는 이월은 없다.
 */
@Service
public class LeaveGrantService {

    private static final Logger log = LoggerFactory.getLogger(LeaveGrantService.class);
    /** 전 직원 부여({@link #grantAll})에 받는 가장 이른 연도. 리포트·공휴일 연도 범위의 아래 끝과 같다 */
    static final int MIN_GRANT_YEAR = 2000;
    static final String ALREADY_RUNNING =
            "연차 부여·재계산이 이미 실행 중입니다(매일 자동 작업이나 다른 관리자의 실행). 끝난 뒤 다시 실행해 주세요.";

    private final EmployeeRepository employeeRepository;
    private final LeaveBalanceRepository balanceRepository;
    private final LeaveBalanceService balanceService;
    private final LeavePeriodCalculator periods;
    private final PolicyService policyService;
    private final LeaveRequestRepository requestRepository;
    /** 매일 배치: 직원마다 따로 커밋해 한 명의 실패가 전 직원 부여를 되돌리지 않게 */
    private final TransactionTemplate perEmployee;
    /** "오늘"을 정하는 시계. 기본은 한국 시각, 날짜 경계 테스트는 계산기와 같은 고정 시계를 넣는다 */
    private final Clock clock;
    /** 전 직원 부여가 한 번에 하나만 돌게(매일 배치는 기다리고, 수동 실행은 {@link #exclusive} 로 409) */
    private final ReentrantLock batchLock = new ReentrantLock();

    @Autowired
    public LeaveGrantService(EmployeeRepository employeeRepository,
                             LeaveBalanceRepository balanceRepository,
                             LeaveBalanceService balanceService,
                             LeavePeriodCalculator periods,
                             PolicyService policyService,
                             LeaveRequestRepository requestRepository,
                             PlatformTransactionManager transactionManager) {
        this(employeeRepository, balanceRepository, balanceService, periods, policyService, requestRepository,
                transactionManager, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    public LeaveGrantService(EmployeeRepository employeeRepository,
                             LeaveBalanceRepository balanceRepository,
                             LeaveBalanceService balanceService,
                             LeavePeriodCalculator periods,
                             PolicyService policyService,
                             LeaveRequestRepository requestRepository,
                             PlatformTransactionManager transactionManager,
                             Clock clock) {
        this.employeeRepository = employeeRepository;
        this.balanceRepository = balanceRepository;
        this.balanceService = balanceService;
        this.periods = periods;
        this.policyService = policyService;
        this.requestRepository = requestRepository;
        this.perEmployee = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** 특정 사용자의 특정 연차 기간을 (재)부여한다. 지난 기간 소멸·마이너스 갚기도 함께 반영. */
    @Transactional
    public LeaveBalance grantForEmployee(Long employeeId, int year) {
        Employee employee = employeeRepository.findById(employeeId).orElseThrow();
        LeavePolicy policy = policyService.getActivePolicy();
        if (year > currentYear(employee, policy)) {
            // 미리 부여하면 지금 기간 잔여가 소멸 처리돼 버린다
            throw new BusinessException(ErrorCode.INVALID_INPUT, "아직 시작하지 않은 연차 기간은 부여할 수 없습니다.");
        }
        int first = periods.firstYear(employee.getHireDate(), policy);
        if (year < first) {
            // 입사 전 기간에는 부여할 연차가 없다. 예전에는 1년·2010년 같은 값으로 빈 잔액 행이 생겼다(점검 L21)
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "입사 전 연차 기간은 부여할 수 없습니다. " + first + "년 기간부터 부여할 수 있습니다.");
        }
        return grant(employee, year, policy);
    }

    /** 특정 사용자의 지금 연차 기간을 (재)부여한다(신규 입사 등). */
    @Transactional
    public LeaveBalance grantCurrentPeriod(Long employeeId) {
        Employee employee = employeeRepository.findById(employeeId).orElseThrow();
        LeavePolicy policy = policyService.getActivePolicy();
        return grant(employee, currentYear(employee, policy), policy);
    }

    /**
     * 재직 중인 전 직원에게 year 에 시작한 연차 기간을 부여한다(관리 전용 계정 포함: 테스트용으로 휴가를 쓸 수 있다).
     * 매일 배치와 같이 직원마다 따로 커밋하고, 실패한 직원이 있으면 끝에 {@link PartialFailure} 로 알린다.
     */
    public int grantAll(int year) {
        // 올해보다 뒤에 시작하는 기간은 없고, 2000년 앞은 리포트·공휴일 연도 범위와 같이 받지 않는다(점검 L21).
        // 범위 안이어도 직원마다 입사 전·아직 시작 전 기간은 아래에서 건너뛴다
        int thisYear = LocalDate.now(clock).getYear();
        if (year < MIN_GRANT_YEAR || year > thisYear) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "연차 부여 연도는 " + MIN_GRANT_YEAR + "년부터 올해(" + thisYear + "년)까지 입력해 주세요.");
        }
        LeavePolicy policy = policyService.getActivePolicy();
        List<Employee> targets = employeeRepository.findByStatus(EmployeeStatus.ACTIVE).stream()
                // 입사 전 기간은 없고, 아직 시작 전인 기간을 부여하면 지금 기간 잔여가 미리 소멸된다.
                // 첫 기간은 직원별 부여와 같이 기간 계산기로 센다: 회계 시작이 4월이면 2026-02 입사자의 첫 기간은 2025 다
                // (예전에는 입사일의 달력 연도로 걸러 이런 직원이 말없이 빠졌다, 2026-11-19 점검 L5)
                .filter(e -> e.getHireDate() == null || year >= periods.firstYear(e.getHireDate(), policy))
                .filter(e -> year <= currentYear(e, policy))
                .toList();
        int count = grantEach(targets, e -> year, policy);
        log.info("연차 부여 배치 완료: {}년 시작 기간, 대상 {}명", year, count);
        return count;
    }

    /**
     * 재직 중인 전 직원에게 각자 지금 연차 기간을 부여한다(매일 배치). 입사 기념일이 지나 새 기간이 시작된 직원은
     * 이때 지난 기간 잔여가 소멸된다(당겨쓴 연차는 새 기간에서 갚는다).
     * 직원마다 따로 커밋한다: 한 명이 실패해도(같은 시각 승인과 잔액 충돌 등) 나머지는 부여되고,
     * 실패한 직원이 있으면 끝에 {@link PartialFailure} 로 알려 자동화 탭에 실패로 남는다(다음 날 배치가 다시 맞춘다).
     * 수동 실행({@link #exclusive})이 돌고 있으면 끝날 때까지 기다렸다가 한다(같은 일이라 결과는 같다).
     */
    public int grantCurrentPeriods() {
        batchLock.lock();
        try {
            LeavePolicy policy = policyService.getActivePolicy();
            int count = grantEach(employeeRepository.findByStatus(EmployeeStatus.ACTIVE),
                    e -> currentYear(e, policy), policy);
            log.info("연차 부여 배치 완료: 직원별 지금 기간, 대상 {}명", count);
            return count;
        } finally {
            batchLock.unlock();
        }
    }

    /**
     * 관리자 수동 부여를 매일 자동 작업(정책 시각)·다른 관리자의 실행과 겹치지 않게 실행한다. 이미 돌고 있으면 기다리지 않고
     * 409 로 안내한다(오류 분석 M5: 같은 잔액 행을 함께 고치다 500 이 났다). 서버가 한 대라 메모리 잠금으로 충분하다.
     */
    public <T> T exclusive(Supplier<T> body) {
        if (!batchLock.tryLock()) {
            throw new BusinessException(ErrorCode.CONFLICT, ALREADY_RUNNING);
        }
        try {
            return body.get();
        } finally {
            batchLock.unlock();
        }
    }

    /** 직원마다 따로 커밋해 부여한다. 실패한 직원은 로그에 남기고 이어 가며, 끝에 {@link PartialFailure} 로 알린다. */
    private int grantEach(List<Employee> targets, ToIntFunction<Employee> yearOf, LeavePolicy policy) {
        int count = 0;
        List<PartialFailure.Failed> failed = new ArrayList<>();
        for (Employee employee : targets) {
            try {
                perEmployee.executeWithoutResult(status -> grant(employee, yearOf.applyAsInt(employee), policy));
                count++;
            } catch (RuntimeException ex) {
                // 서버 로그에는 이름을 쓰지 않는다(2026-10-29 추가 결정 1). 이름은 수동 실행 응답(failed)에만 간다
                log.error("연차 부여 실패: 직원 ID {}", employee.getId(), ex);
                failed.add(new PartialFailure.Failed(employee.getId(), employee.getName()));
            }
        }
        if (!failed.isEmpty()) {
            log.warn("연차 부여: {}명 부여, {}명 실패", count, failed.size());
            throw new PartialFailure(count, failed);
        }
        return count;
    }

    /**
     * 일부 직원만 부여하지 못했다. 나머지 직원은 이미 커밋됐다. 자동화 탭에는 실패로 남고(다음 날 배치가 다시 맞춘다),
     * 관리자 수동 실행은 200 과 실패한 직원 이름 목록으로 돌려준다({@code LeaveAdminController}).
     * <p>문구에는 이름 대신 직원 번호("직원 #12")를 쓴다. 이 문구는 자동화 실행 기록(scheduled_job_runs, 암호화하지 않는 표)과
     * 서버 로그에 그대로 남기 때문이다. 자동화 탭은 보여 줄 때 번호를 이름으로 바꾼다(2026-10-30, 개인정보 암호화 결정).
     */
    public static final class PartialFailure extends BusinessException {
        private final int granted;
        private final List<String> failed;

        /** 부여하지 못한 직원 한 명 */
        public record Failed(Long employeeId, String name) {
        }

        PartialFailure(int granted, List<Failed> failed) {
            super(ErrorCode.INTERNAL_ERROR, "연차 부여: " + granted + "명 부여, " + failed.size() + "명 실패("
                    + String.join(", ", failed.subList(0, Math.min(5, failed.size())).stream()
                            .map(f -> JobRunRecorder.employeeRef(f.employeeId())).toList())
                    + (failed.size() > 5 ? " 외" : "") + ")");
            this.granted = granted;
            this.failed = failed.stream().map(Failed::name).toList();
        }

        public int granted() {
            return granted;
        }

        /** 실패한 직원 이름(수동 실행 응답용, DB·로그에는 남지 않는다) */
        public List<String> failed() {
            return failed;
        }
    }

    private int currentYear(Employee employee, LeavePolicy policy) {
        // 입사 예정자는 첫 기간(입사 연도)을 미리 부여한다
        LocalDate hireDate = employee.getHireDate();
        return periods.yearOf(hireDate, LocalDate.now(clock), policy);
    }

    /**
     * 휴직이 확정·기간 변경·취소된 뒤 그 날들에 기대는 부여를 다시 계산한다(휴직 결정 8). 휴직 서비스가 같은 트랜잭션에서
     * 부른다(휴직 변경이 DB 에 반영된 뒤 읽는다).
     * <ul>
     *   <li>대상: years 중 입사 기간 이후이고 지금 기간까지인 것. 아직 시작하지 않은 기간은 부여하지 않는다(그 기간이 시작되면
     *       매일 부여가 휴직을 반영한다). 지난 기간은 잔액 행이 있을 때만.</li>
     *   <li>저장된 부여와 새로 계산한 부여가 같으면 아무것도 하지 않는다(잠금도 잡지 않는다).</li>
     *   <li>다르면 관리자 수동 부여처럼 {@link #exclusive} 안에서(매일 부여·다른 관리자의 실행과 겹치면 409) 처음 바뀐 기간부터
     *       지금 기간까지 오름차순으로 정리한다: 바뀐 기간과 지금 기간은 다시 부여하고, 그 사이 기간은 부여는 그대로 두고 앞 기간
     *       정리만 다시 한다(앞 기간의 마이너스·소멸이 다음 기간으로 이어지게, {@link #resettle}).</li>
     *   <li>이미 끝난 기간의 부여가 줄면 그 기간에 소멸된 연차에서 먼저 되돌려 메우고, 그래도 모자란 몫만 다음 기간에서
     *       갚는다({@link #giveBackExpired}, 2026-11-19 점검 M). 끝난 기간의 부여가 늘면 그 기간에는 더 쓸 수 없으니 다음 정리에서
     *       다시 소멸한다(다음 기간에 넘어간 마이너스가 있었으면 그만큼 줄어든다).</li>
     * </ul>
     *
     * @return 다시 부여한 기간(연도, 오름차순). 없으면 빈 목록
     */
    @Transactional
    public List<Integer> regrantForAbsence(Long employeeId, Collection<Integer> years) {
        Employee employee = employeeRepository.findById(employeeId).orElseThrow();
        LeavePolicy policy = policyService.getActivePolicy();
        int current = currentYear(employee, policy);
        int first = periods.firstYear(employee.getHireDate(), policy);
        List<Integer> changed = new TreeSet<>(years).stream()
                .filter(y -> y >= first && y <= current)
                .filter(y -> grantDiffers(employee, y, policy, y == current))
                .toList();
        if (changed.isEmpty()) {
            return changed;
        }
        return exclusive(() -> {
            List<Integer> done = new ArrayList<>(changed);
            for (int y = changed.get(0); y <= current; y++) {
                if (changed.contains(y) || y == current) {
                    grant(employee, y, policy);
                } else {
                    // 사이 기간: 부여는 그대로, 앞 기간에서 넘어오는 마이너스·소멸만 다시 맞춘다
                    resettle(employee, y, policy);
                }
            }
            if (done.get(done.size() - 1) < current) {
                done.add(current);
            }
            return done;
        });
    }

    /** 저장된 부여와 지금 계산한 부여가 다른지. 잔액 행이 없으면 지금 기간만 0 으로 보고 견주고, 지난 기간은 건너뛴다 */
    private boolean grantDiffers(Employee employee, int year, LeavePolicy policy, boolean currentPeriod) {
        BigDecimal entitlement = periods.entitlement(employee.getId(), employee.getHireDate(), year, policy);
        return balanceRepository.findByEmployeeIdAndYear(employee.getId(), year)
                .map(b -> b.getGranted().compareTo(entitlement) != 0)
                .orElse(currentPeriod && entitlement.signum() != 0);
    }

    private LeaveBalance grant(Employee employee, int year, LeavePolicy policy) {
        // 장기근속 포상(근속 N년이 되는 기간에 한 번)도 포함된 부여 일수. "비율 차감" 휴직이 있으면 줄어든다(휴직 결정 8)
        BigDecimal entitlement = periods.entitlement(employee.getId(), employee.getHireDate(), year, policy);

        LeaveBalance balance = balanceService.getOrCreate(employee.getId(), year);
        BigDecimal remainingBefore = balance.remaining();
        balance.setGranted(entitlement);
        settle(employee, year, policy, balance, remainingBefore);
        return balance;
    }

    /** 부여는 그대로 두고 앞 기간 정리만 다시 한다(잔액 행이 있을 때만). {@link #regrantForAbsence} 의 사이 기간용 */
    private void resettle(Employee employee, int year, LeavePolicy policy) {
        balanceRepository.findByEmployeeIdAndYear(employee.getId(), year)
                .ifPresent(b -> settle(employee, year, policy, b, b.remaining()));
    }

    /** 앞 기간을 정리하고, 이 기간이 이미 끝났으면 줄어든 잔여를 이 기간에 소멸된 연차에서 메운다 */
    private void settle(Employee employee, int year, LeavePolicy policy, LeaveBalance balance,
                        BigDecimal remainingBefore) {
        settlePreviousPeriods(employee.getId(), year, balance);
        if (year < currentYear(employee, policy)) {
            giveBackExpired(balance, remainingBefore);
        }
    }

    /**
     * 이미 끝난 기간의 잔여가 줄었으면(지난 날짜 "비율 차감" 휴직으로 부여가 줄었거나 앞 기간의 마이너스가 새로 넘어왔다)
     * 그 기간에 소멸된 연차에서 줄어든 만큼(소멸된 몫까지만) 되돌린다(2026-11-19 점검 M). 쓰지 않아 소멸된 연차가 줄어든
     * 부여를 먼저 메우고, 그래도 마이너스인 몫만 당겨쓴 연차로 다음 기간에서 갚는다({@link #settlePreviousPeriods}).
     * 예: 부여 15·사용 5·소멸 10 인 기간이 11로 줄면 소멸 6, 잔여 0(다음 기간에서 갚을 것 없음). 예전에는 잔여 −4 가 다음
     * 기간에서 빠져 11일 중 5일만 쓴 직원이 4일을 더 잃었다.
     * 잔여가 늘거나 그대로면 아무것도 하지 않는다(늘어난 몫은 다음 정리에서 소멸한다). 되돌린 뒤 잔여는 바뀌기 전보다 크지 않다.
     */
    private static void giveBackExpired(LeaveBalance balance, BigDecimal remainingBefore) {
        BigDecimal back = remainingBefore.subtract(balance.remaining()).min(balance.getExpired());
        if (back.signum() > 0) {
            balance.reclaimExpired(back);
        }
    }

    /**
     * 지난 기간을 정리한다. 남은 연차(양수)는 이월하지 않고 모두 소멸한다(2026-10-20 결정, 보안 점검 L4).
     * 그보다 오래된 기간에 남은 잔여(서버가 오래 꺼져 있었거나 지난 휴가가 취소돼 돌아온 연차)도 모두 소멸한다.
     * 매일 다시 계산해도 이미 소멸한 몫은 잔여에 없으니 두 번 소멸하지 않고, 지난 기간 휴가가 취소돼 돌아온 연차는
     * 다음 배치에서 소멸한다.
     * 지난 기간 날짜로 결재 대기 중인 신청의 몫은 소멸하지 않고 남겨 둔다: 기산일 뒤에 승인돼도 잔여가 있어야 한다.
     * 반려·취소되면 그 몫이 다음 배치에서 소멸된다.
     *
     * <p>당겨쓴 연차(마이너스 잔여)는 이번 기간 carriedOver 에 음수로 넣어 갚는다. 마이너스 허용 정책과 상관없이
     * 항상(docs/decisions/2026-10-13-negative-leave-repayment.md). 지난 기간 기록은 그대로 음수로 남아 매일 다시
     * 계산해도 두 번 빠지지 않는다. 판단은 승인된 것만 본다(결재 대기는 승인된 뒤 다음 배치에서).
     * carriedOver 는 매번 덮어쓴다: 갚을 것이 없으면 0. 예전에 이월을 허용하던 때 넘어온 양수 carriedOver 도 0이 된다.
     */
    private void settlePreviousPeriods(Long employeeId, int year, LeaveBalance current) {
        balanceRepository.findByEmployeeIdAndYear(employeeId, year - 1).ifPresent(prev -> {
            if (prev.remaining().signum() < 0) {
                current.setCarriedOver(prev.remaining());
                return;
            }
            current.setCarriedOver(BigDecimal.ZERO);
            BigDecimal pending = requestRepository.sumPendingDeductedDays(employeeId, year - 1).max(BigDecimal.ZERO);
            BigDecimal settle = prev.remaining().subtract(pending);
            if (settle.signum() > 0) {
                prev.expire(settle);
            }
        });
        balanceRepository.findByEmployeeIdOrderByYearDesc(employeeId).stream()
                .filter(b -> b.getYear() < year - 1 && b.remaining().signum() > 0)
                .forEach(LeaveBalance::expireRemaining);
    }
}
