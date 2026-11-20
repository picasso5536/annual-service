package com.company.leave.absence.dto;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceMaxUnit;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.common.validation.SingleLine;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class AbsenceTypeDtos {

    private AbsenceTypeDtos() {
    }

    /**
     * 휴직 종류 한 줄.
     *
     * @param maxAmount 한 번 신청할 수 있는 최대 기간의 숫자. maxUnit 과 함께 null 이면 정하지 않은 것이고 한 번에 10년까지다
     *                  (2026-11-20 사용자 결정)
     */
    public record Item(Long id, String name, AbsenceCategory category, boolean countsAsAttendance,
                       Integer maxAmount, AbsenceMaxUnit maxUnit, boolean reasonRequired, int sortOrder) {
        public static Item from(AbsenceType t) {
            return new Item(t.getId(), t.getName(), t.getCategory(), t.isCountsAsAttendance(), t.getMaxAmount(),
                    t.getMaxUnit(), t.isReasonRequired(), t.getSortOrder());
        }
    }

    /**
     * 추가·수정. 최대 기간의 범위(일 1~3650, 개월 1~120, 2026-11-20 사용자 결정(점검 L1): 모두 10년)와 숫자·단위 짝은 서비스가 한글 안내와 함께 확인한다.
     * 둘 다 비우면 한 번에 10년까지다.
     */
    public record Request(
            @NotBlank @Size(max = 60) @SingleLine(label = "휴직 종류 이름") String name,
            @NotNull AbsenceCategory category,
            @NotNull Boolean countsAsAttendance,
            Integer maxAmount,
            AbsenceMaxUnit maxUnit,
            @NotNull Boolean reasonRequired) {
    }

    /** 순서 바꾸기: 모든 휴직 종류 id 를 새 순서대로 */
    public record Order(@NotNull @Size(max = 500) List<Long> ids) {
    }
}
