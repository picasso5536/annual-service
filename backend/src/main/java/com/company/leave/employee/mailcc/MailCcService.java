package com.company.leave.employee.mailcc;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 휴가 메일 참조(개인 설정, docs/decisions/2026-10-20-auto-approval-and-mail-cc.md 2장).
 * 직원마다 "내 휴가 메일을 참조로 받을 사람"을 고르고, 캘린더가 바뀌는 일(승인·등록·확정 취소)에 그 사람들에게 안내 메일을 보낸다.
 * <ul>
 *   <li>받을 수 있는 사람 = 재직자, 관리 전용 계정이 아니고, 메일 주소가 있는 사람(본인 제외)</li>
 *   <li>고른 사람 중 지금 받을 수 있는 사람이 없으면(안 골랐거나 모두 퇴사) 받을 수 있는 재직자 전원에게 보낸다</li>
 *   <li>퇴사자 행은 지우지 않고 조회 때 뺀다(복직하면 다시 받는다). 화면에도 지금 받을 수 있는 사람만 보인다</li>
 *   <li>오늘 휴직 중인 사람(로그인할 수 없다, 휴직 결정 7)은 보낼 때만 뺀다: 고른 목록에는 남아 복직하면 다시 받는다.
 *       고른 사람이 모두 휴직 중이면 퇴사와 같이 "받을 수 있는 사람이 없음"으로 보고 재직자 전원(휴직자 제외)에게 보낸다</li>
 * </ul>
 */
@Service
public class MailCcService {

    /** 한 사람이 고를 수 있는 최대 인원 */
    static final int MAX_SELECTED = 200;

    private final MailCcRepository repository;
    private final EmployeeRepository employeeRepository;
    private final AbsenceStatusLookup absenceLookup;

    /** 휴직을 보지 않는 서비스(휴직과 상관없는 테스트용) */
    public MailCcService(MailCcRepository repository, EmployeeRepository employeeRepository) {
        this(repository, employeeRepository, AbsenceStatusLookup.none());
    }

    @Autowired
    public MailCcService(MailCcRepository repository, EmployeeRepository employeeRepository,
                         AbsenceStatusLookup absenceLookup) {
        this.repository = repository;
        this.employeeRepository = employeeRepository;
        this.absenceLookup = absenceLookup;
    }

    /** 화면에 보이는 직원 한 명. */
    /**
     * @param departmentIds 화면에서 부서를 체크하면 그 부서 사람을 함께 체크하는 데 쓴다(저장은 사람 목록 그대로).
     *                      여러 팀을 맡은 팀장은 맡은 팀 모두에 든다(2026-10-23 사용자 결정)
     */
    public record Person(Long id, String name, Long departmentId, List<Long> departmentIds, String departmentName,
                         String position) {

        static Person of(Employee e) {
            return new Person(e.getId(), e.getName(), e.getDepartmentId(), e.getMemberDepartmentIds(),
                    e.getTeamNames(), e.getPosition());
        }
    }

    /**
     * 참조 안내를 받을 사람.
     *
     * @param chosen 신청자가 직접 고른 사람이면 true, 고르지 않아 재직자 전원이면 false("동료에게 종류 숨기기" 종류를 가릴지 정한다)
     */
    public record Recipients(List<Employee> people, boolean chosen) {
    }

    /** 내가 고른 사람(지금 받을 수 있는 사람만). 비어 있으면 재직자 전원에게 간다. */
    @Transactional(readOnly = true)
    public List<Person> selected(Long employeeId) {
        return chosenPeople(employeeId).stream().map(Person::of).toList();
    }

    /** 고를 수 있는 사람: 받을 수 있는 재직자(본인 제외), 부서 → 이름 순. */
    @Transactional(readOnly = true)
    public List<Person> candidates(Long employeeId) {
        return employeeRepository.findByStatus(EmployeeStatus.ACTIVE).stream()
                .filter(e -> canReceive(e) && !e.getId().equals(employeeId))
                .map(Person::of)
                .sorted(Comparator.comparing((Person p) -> p.departmentName(), Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Person::name))
                .toList();
    }

    /**
     * 고른 사람을 저장한다(통째로 바꿈). 빈 목록이면 재직자 전원에게 가는 기본으로 돌아간다.
     *
     * @throws BusinessException 본인·퇴사자·관리 전용 계정·없는 직원이 섞였거나 너무 많을 때
     */
    @Transactional
    public List<Person> save(Long employeeId, Collection<Long> ccIds) {
        Set<Long> ids = new LinkedHashSet<>(ccIds);
        ids.remove(null);
        if (ids.size() > MAX_SELECTED) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "참조는 " + MAX_SELECTED + "명까지 고를 수 있습니다.");
        }
        if (ids.contains(employeeId)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "본인은 참조로 고를 수 없습니다.");
        }
        Map<Long, Employee> found = employeeRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity()));
        if (found.size() != ids.size() || !found.values().stream().allMatch(MailCcService::canReceive)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "참조로 고를 수 없는 직원이 있습니다(퇴사했거나 메일을 받을 수 없는 계정). 목록을 새로 불러와 다시 골라 주세요.");
        }
        repository.replace(employeeId, ids);
        return selected(employeeId);
    }

    /**
     * 신청자의 휴가 참조 안내를 받을 사람. 고른 사람이 있으면 그 사람들, 없으면 받을 수 있는 재직자 전원.
     * 어느 쪽인지 정한 뒤 exclude(담당 팀장처럼 이미 결과 메일을 받는 사람, 처리한 사람)를 뺀다: 고른 사람이 담당 팀장
     * 한 명뿐이면 아무에게도 보내지 않는다(전원으로 넓히지 않는다).
     */
    @Transactional(readOnly = true)
    public Recipients recipientsFor(Employee applicant, Collection<Long> exclude) {
        Set<Long> onAbsence = absenceLookup.employeeIdsOnAbsenceToday();
        List<Employee> chosen = chosenPeople(applicant.getId()).stream()
                .filter(e -> !onAbsence.contains(e.getId()))
                .toList();
        boolean explicit = !chosen.isEmpty();
        List<Employee> base = explicit ? chosen : employeeRepository.findByStatus(EmployeeStatus.ACTIVE).stream()
                .filter(MailCcService::canReceive)
                .filter(e -> !onAbsence.contains(e.getId()))
                .toList();
        Set<String> seen = new LinkedHashSet<>();
        List<Employee> people = base.stream()
                .filter(e -> !e.getId().equals(applicant.getId()) && !exclude.contains(e.getId()))
                .filter(e -> seen.add(e.getEmail().toLowerCase()))
                .toList();
        return new Recipients(people, explicit);
    }

    /**
     * 휴직 일정 공유 메일을 받을 사람(docs/decisions/2026-11-17-leave-of-absence.md "사용자 임시 결정", 2026-11-19).
     * 휴가와 달리 직원이 <b>직접 고른 사람만</b> 받는다: 아무도 고르지 않았으면(휴가라면 재직자 전원) 빈 목록이다.
     * 본인과 exclude(결과를 이미 아는 처리한 사람 등)를 빼고, 같은 주소는 한 번만 넣는다.
     */
    @Transactional(readOnly = true)
    public List<Employee> chosenRecipientsFor(Employee employee, Collection<Long> exclude) {
        Set<String> seen = new LinkedHashSet<>();
        Set<Long> onAbsence = absenceLookup.employeeIdsOnAbsenceToday();
        return chosenPeople(employee.getId()).stream()
                .filter(e -> !e.getId().equals(employee.getId()) && !exclude.contains(e.getId()))
                .filter(e -> !onAbsence.contains(e.getId()))
                .filter(e -> seen.add(e.getEmail().toLowerCase()))
                .toList();
    }

    private List<Employee> chosenPeople(Long employeeId) {
        List<Long> ids = repository.findCcIds(employeeId);
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, Employee> found = employeeRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity()));
        return ids.stream().map(found::get)
                .filter(e -> e != null && canReceive(e) && !e.getId().equals(employeeId))
                .toList();
    }

    /** 참조 안내를 받을 수 있는 사람: 재직, 관리 전용 계정 아님, 메일 주소 있음. */
    static boolean canReceive(Employee e) {
        return e.isActive() && !e.isSystemAccount() && e.getEmail() != null && e.getEmail().contains("@");
    }
}
