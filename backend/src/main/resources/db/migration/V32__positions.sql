-- 직급 목록(2026-10-27 사용자 요청·결정, docs/decisions/2026-10-27-positions.md).
-- 인사관리자가 시스템 설정에서 직급을 만들고 사용자 관리에서 골라 부여한다. 직원은 개인 설정에서 바꿀 수 없다.
-- 예전에는 사용자마다 직급을 글자로 적었다(employees.position). 지금 쓰인 이름을 그대로 목록으로 옮기고 사용자에 연결한다.

-- 직급: 이름(50자, 겹치지 않음)과 목록 순서
CREATE TABLE positions (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(50) NOT NULL,
    sort_order  INTEGER     NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_positions_name UNIQUE (name)
);

-- 지금 쓰인 직급(앞뒤 공백 제거, 빈 값 제외)을 이름순으로 넣는다. 순서는 시스템 설정에서 바꾼다
INSERT INTO positions (name, sort_order)
SELECT name, (ROW_NUMBER() OVER (ORDER BY name))::INTEGER - 1
FROM (SELECT DISTINCT TRIM(position) AS name
      FROM employees
      WHERE position IS NOT NULL AND TRIM(position) <> '') used;

-- 사용자 ↔ 직급. 쓰는 사용자가 있는 직급은 지우지 못한다(외래 키, 화면도 막는다)
ALTER TABLE employees ADD COLUMN position_id BIGINT REFERENCES positions (id);
UPDATE employees e SET position_id = p.id FROM positions p WHERE p.name = TRIM(e.position);
CREATE INDEX idx_employees_position_id ON employees (position_id);

ALTER TABLE employees DROP COLUMN position;
