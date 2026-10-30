-- 권한 매핑 테이블 이름을 줄인다(2026-10-30 사용자 결정): employee_department_roles → role_assignments.
--   "누가 · 어느 부서에서 · 어떤 권한"을 한 줄로 적는 표를 권한 관리(RBAC)에서 흔히 부르는 이름(role assignment)으로 바꾼다.
--   칸·제약 내용은 그대로이고 이름만 바꾼다. 팀장 제약 ex_one_team_lead_per_department 는 이름에 표 이름이 없어 둔다.
--   V35 는 입사일·퇴사일 암호화(자바 마이그레이션)가 쓴다.
ALTER TABLE employee_department_roles RENAME TO role_assignments;
ALTER SEQUENCE employee_department_roles_id_seq RENAME TO role_assignments_id_seq;
ALTER INDEX employee_department_roles_pkey RENAME TO role_assignments_pkey;
ALTER TABLE role_assignments RENAME CONSTRAINT uq_employee_department_roles TO uq_role_assignments;
ALTER INDEX idx_employee_department_roles_department RENAME TO idx_role_assignments_department;
-- PostgreSQL 이 V20 때 자동으로 붙인 이름도 맞춘다
ALTER TABLE role_assignments RENAME CONSTRAINT employee_department_roles_employee_id_fkey TO role_assignments_employee_id_fkey;
ALTER TABLE role_assignments RENAME CONSTRAINT employee_department_roles_department_id_fkey TO role_assignments_department_id_fkey;
ALTER TABLE role_assignments RENAME CONSTRAINT employee_department_roles_role_check TO role_assignments_role_check;
