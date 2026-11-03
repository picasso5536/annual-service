package com.company.leave.position;

import com.company.leave.common.validation.SingleLine;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class PositionDtos {

    private PositionDtos() {
    }

    /**
     * 직급 한 줄.
     *
     * @param employeeCount 이 직급을 쓰는 사용자 수(퇴사자 포함). 0 보다 크면 지울 수 없다
     */
    public record Item(Long id, String name, int sortOrder, long employeeCount) {
    }

    /** 추가·이름 바꾸기 */
    public record Request(@NotBlank @Size(max = 50) @SingleLine(label = "직급명") String name) {
    }

    /** 순서 바꾸기: 모든 직급 id 를 새 순서대로 */
    public record Order(@NotNull @Size(max = 500) List<Long> ids) {
    }
}
