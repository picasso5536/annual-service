package com.company.leave.policy.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.leave.domain.HalfDayPart;
import java.time.LocalTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 근무 시간({@link WorkHours}): 반차·시간차의 시각 계산과 정책 값의 순서 검사.
 * <p>지키는 규칙: 오전 반차 = 출근~경계, 오후 반차 = 경계~퇴근, 시간차는 점심시간을 지나면 그만큼 늦게 끝나고
 * 근무 시간 밖·점심시간 시작은 안 된다. 근거: 2026-10-23 사용자 결정(시간차 시각 선택, 반차와 겹치면 막기),
 * docs/policy/policy-overview.md 5장 "기본".
 */
@DisplayName("근무 시간과 반차·시간차 시각")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WorkHoursTest {

    private static final WorkHours 기본 = WorkHours.DEFAULT;

    // 반차 4시간 = 오전 09~14시(점심 포함), 오후 14~18시. 경계 시각이 두 반차를 나눈다.
    @Test
    void 반차_시각은_출근_경계_퇴근으로_나뉜다() {
        // when & then: 오전 09:00~14:00, 오후 14:00~18:00
        assertThat(기본.halfDay(HalfDayPart.AM).label()).isEqualTo("09:00~14:00");
        assertThat(기본.halfDay(HalfDayPart.PM).label()).isEqualTo("14:00~18:00");
    }

    // 점심시간은 쉬는 시간이 아니라 근무 밖이라, 지나가면 그만큼 끝을 늦춰 실제로 쉰 근무 시간이 신청 시간과 같게 한다.
    @Test
    void 점심시간을_지나는_시간차만_끝이_늦어진다() {
        // when & then: 11:00 2시간은 14:00, 13:00 2시간은 15:00, 10:00 2시간(12:00에 끝남)은 그대로 12:00
        assertThat(기본.hourly(LocalTime.of(11, 0), 2).label()).isEqualTo("11:00~14:00");
        assertThat(기본.hourly(LocalTime.of(13, 0), 2).label()).isEqualTo("13:00~15:00");
        assertThat(기본.hourly(LocalTime.of(10, 0), 2).label()).isEqualTo("10:00~12:00");
    }

    // 경계: 퇴근 시각에 딱 끝나는 것은 되고, 넘으면 안 된다. 점심시간 중 시작과 출근 전 시작도 막는다.
    @Test
    void 근무_시간_밖이나_점심시간에_시작하는_시간차는_안_된다() {
        // when & then: 15:00 3시간(18:00 끝)은 되고, 16:00 3시간·12:00 시작·08:59 시작은 거부
        assertThat(기본.hourly(LocalTime.of(15, 0), 3).end()).isEqualTo(LocalTime.of(18, 0));
        assertThatThrownBy(() -> 기본.hourly(LocalTime.of(16, 0), 3)).hasMessageContaining("퇴근 시각");
        assertThatThrownBy(() -> 기본.hourly(LocalTime.of(12, 0), 1)).hasMessageContaining("점심시간");
        assertThatThrownBy(() -> 기본.hourly(LocalTime.of(8, 59), 1)).hasMessageContaining("출근 시각");
    }

    // 겹침은 끝 시각을 포함하지 않는다: 오전 반차(~14:00) 뒤 14:00 시작 시간차는 겹치지 않는다.
    @Test
    void 끝_시각에_이어_시작하면_겹치지_않는다() {
        // when & then: 09~14 와 14~15 는 안 겹치고, 09~14 와 13~15 는 겹친다
        WorkHours.TimeWindow 오전 = 기본.halfDay(HalfDayPart.AM);
        assertThat(오전.overlaps(new WorkHours.TimeWindow(LocalTime.of(14, 0), LocalTime.of(15, 0)))).isFalse();
        assertThat(오전.overlaps(new WorkHours.TimeWindow(LocalTime.of(13, 0), LocalTime.of(15, 0)))).isTrue();
    }

    // 정책 화면에서 순서가 뒤바뀐 값을 저장하면 반차·시간차 계산이 모두 틀어진다. 저장 전에 막는다.
    @Test
    void 순서가_맞지_않는_근무_시간은_만들_수_없다() {
        // when & then: 점심 시작이 출근보다 이름, 경계가 점심시간 안, 퇴근이 점심 끝보다 이름은 거부
        assertThatThrownBy(() -> new WorkHours(LocalTime.of(9, 0), LocalTime.of(8, 0), LocalTime.of(13, 0),
                LocalTime.of(18, 0), LocalTime.of(14, 0))).hasMessageContaining("출근 < 점심 시작");
        assertThatThrownBy(() -> new WorkHours(LocalTime.of(9, 0), LocalTime.of(12, 0), LocalTime.of(13, 0),
                LocalTime.of(18, 0), LocalTime.of(12, 30))).hasMessageContaining("점심시간 밖");
        assertThatThrownBy(() -> new WorkHours(LocalTime.of(9, 0), LocalTime.of(12, 0), LocalTime.of(13, 0),
                LocalTime.of(12, 30), LocalTime.of(10, 0))).isInstanceOf(IllegalArgumentException.class);
    }
}
