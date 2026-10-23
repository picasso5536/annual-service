-- 권한을 직원·부서·권한 매핑으로 저장한다(2026-10-23 사용자 결정, docs/decisions/2026-10-23-department-role-mapping.md).
--   한 사람이 여러 팀의 팀장일 수 있고, MLsoft(최상위 부서) 인사관리자이면서 경영지원팀 팀장일 수 있다.
--   - TEAM_LEAD    : 그 부서의 팀장. 부서마다 한 줄만(예전 departments.lead_id)
--   - HR_ADMIN     : 인사관리자. 부서는 최상위 부서로 고정
--   - SYSTEM_ADMIN : 관리 전용 계정(admin). 부서는 최상위 부서로 고정
--   줄이 하나도 없으면 사원이다(EMPLOYEE 는 줄을 만들지 않는다).
CREATE TABLE employee_department_roles (
    id             BIGSERIAL PRIMARY KEY,
    employee_id    BIGINT      NOT NULL REFERENCES employees (id) ON DELETE CASCADE,
    department_id  BIGINT      NOT NULL REFERENCES departments (id) ON DELETE CASCADE,
    role           VARCHAR(30) NOT NULL CHECK (role IN ('SYSTEM_ADMIN', 'HR_ADMIN', 'TEAM_LEAD')),
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- 팀장을 바꿀 때 한 트랜잭션 안에서 지우고 넣는 순서가 바뀌어도 되도록 커밋 때 검사한다
    CONSTRAINT uq_employee_department_roles UNIQUE (employee_id, department_id, role) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ex_one_team_lead_per_department EXCLUDE USING btree (department_id WITH =)
        WHERE (role = 'TEAM_LEAD') DEFERRABLE INITIALLY DEFERRED
);
CREATE INDEX idx_employee_department_roles_department ON employee_department_roles (department_id);

-- 최상위 부서가 없는데 인사관리자·시스템 관리자가 있으면(부서를 만들기 전 DB) 기본 최상위 부서를 만든다(CoreDataInitializer 와 같은 이름)
INSERT INTO departments (name, parent_id, sort_order)
SELECT '본사', NULL, 0
WHERE NOT EXISTS (SELECT 1 FROM departments WHERE parent_id IS NULL)
  AND EXISTS (SELECT 1 FROM employees WHERE role IN ('HR_ADMIN', 'SYSTEM_ADMIN'));

-- 부서장 → TEAM_LEAD 줄
INSERT INTO employee_department_roles (employee_id, department_id, role)
SELECT lead_id, id, 'TEAM_LEAD' FROM departments WHERE lead_id IS NOT NULL;

-- 인사관리자·시스템 관리자 → 최상위 부서(여럿이면 화면 순서로 첫 번째)의 줄
INSERT INTO employee_department_roles (employee_id, department_id, role)
SELECT e.id,
       (SELECT d.id FROM departments d WHERE d.parent_id IS NULL ORDER BY d.sort_order, d.name, d.id LIMIT 1),
       e.role
FROM employees e
WHERE e.role IN ('HR_ADMIN', 'SYSTEM_ADMIN');

-- 팀장 권한만 있고 맡은 부서가 없던 사람(예: 퇴사한 팀장)은 줄이 없어 사원이 된다
ALTER TABLE departments DROP COLUMN lead_id;
ALTER TABLE employees DROP COLUMN role;
