package com.company.leave.employee.repository;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * 직접 구현한 직원 조회. 이메일·이름·전화번호가 암호문이라(V33·V34) Spring Data 가 이름으로 만들어 주는 질의(findByEmail 등)는
 * 맞는 줄을 찾지 못한다. 그래서 같은 이름의 메서드를 여기서 지문 칸(email_hash)이나 자바 비교로 구현한다
 * (구현이 있으면 Spring Data 는 이름으로 질의를 만들지 않는다).
 */
public interface EmployeeRepositoryCustom {

    Page<Employee> search(EmployeeSearchCondition condition, Pageable pageable);

    /** 이메일(로그인 아이디)로 찾기. 앞뒤 공백과 대소문자를 가리지 않는다(지문 칸으로 찾는다) */
    Optional<Employee> findByEmail(String email);

    /** 대소문자를 가리지 않고 같은 이메일(중복 검사용). 중복 금지가 지문 칸에 걸려 있어 많아야 한 명 */
    List<Employee> findAllByEmailIgnoreCase(String email);

    /** 이 끝("@회사도메인")으로 끝나는 이메일을 가진 직원이 있는지. 로그인 실패 기록에서 회사 도메인인지 볼 때 쓴다 */
    boolean existsByEmailEndingWithIgnoreCase(String suffix);

    /** 모든 직원의 이름·이메일·전화번호(복호화된 값). 검색어를 자바에서 맞춰 볼 때 쓴다 */
    List<EmployeeText> findAllTexts();

    /** 이 상태인 직원의 이름·이메일·전화번호(복호화된 값). 상태 칸으로만 거르고 전화번호는 자바에서 비교할 때 쓴다(전화번호 중복 검사) */
    List<EmployeeText> findTextsByStatus(EmployeeStatus status);
}
