package com.company.leave.calendar.holiday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 공휴일 API 응답 파서 + 요청 URL + HTTP 호출(MockRestServiceServer). 응답 예시는 실제 API(2027년 3월·5월) 응답 형태 그대로.
 * 공공데이터포털 특일 정보 API 는 건수에 따라 모양이 바뀌고(1건이면 객체, 0건이면 빈 문자열) 오류를 XML 로 줄 때가 있어
 * 그 모든 경우를 지킨다. 서비스 키는 요청에서 바르게 인코딩하고 로그·화면 문구에는 드러나지 않아야 한다(SEC-L23).
 * 근거: docs/developer/developer-guide.md 9장(공휴일 동기화), HolidayApiClient 클래스 주석.
 */
@DisplayName("공휴일 API 클라이언트")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HolidayApiClientTest {

    private static final String BASE = "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService";

    // 파서·URL 검사에 쓰는 클라이언트(실제 호출은 하지 않는다)
    private final HolidayApiClient client = 클라이언트("test-key");

    // 여러 건일 때의 기본 모양: 날짜(locdate)·이름·공휴일 여부를 모두 읽는다
    @Test
    void item이_배열이면_모두_읽는다() {
        // given: 2027년 5월, 공휴일 세 건이 배열로 온 응답
        String body = """
                {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},"body":{"items":{"item":[
                {"dateKind":"01","dateName":"노동절","isHoliday":"Y","locdate":20270501,"seq":2},
                {"dateKind":"01","dateName":"대체공휴일(노동절)","isHoliday":"Y","locdate":20270503,"seq":1},
                {"dateKind":"01","dateName":"어린이날","isHoliday":"Y","locdate":20270505,"seq":1}
                ]},"numOfRows":100,"pageNo":1,"totalCount":3}}}
                """;

        // when: 해석한다
        List<HolidayApiClient.HolidayItem> items = client.parse(body, 2027, 5);

        // then: 세 날짜가 순서대로, 이름도 그대로, 모두 공휴일이다
        assertThat(items).extracting(HolidayApiClient.HolidayItem::date).containsExactly(
                LocalDate.of(2027, 5, 1), LocalDate.of(2027, 5, 3), LocalDate.of(2027, 5, 5));
        assertThat(items.get(1).name()).isEqualTo("대체공휴일(노동절)");
        assertThat(items).allMatch(HolidayApiClient.HolidayItem::holiday);
    }

    // 이 API 는 한 건이면 배열이 아니라 객체 하나로 준다. 배열만 받으면 공휴일이 하나뿐인 달(3월 등)이 통째로 실패한다
    @Test
    void item이_하나면_객체로_와도_목록으로_읽는다() {
        // given: 2027년 3월, 삼일절 한 건이 객체로 온 응답
        String body = """
                {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},"body":{"items":{"item":
                {"dateKind":"01","dateName":"삼일절","isHoliday":"Y","locdate":20270301,"seq":1}
                },"numOfRows":100,"pageNo":1,"totalCount":1}}}
                """;

        // when: 해석한다
        List<HolidayApiClient.HolidayItem> items = client.parse(body, 2027, 3);

        // then: 한 건짜리 목록
        assertThat(items).containsExactly(
                new HolidayApiClient.HolidayItem(LocalDate.of(2027, 3, 1), "삼일절", true));
    }

    // 공휴일 없는 달(4월 등)은 items 가 객체가 아니라 "" 로 온다. 오류로 보면 매년 동기화가 실패한다
    @Test
    void 결과가_없어_items가_빈_문자열이면_빈_목록이다() {
        // given: totalCount 0, items 는 빈 문자열
        String body = """
                {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},"body":{"items":"","numOfRows":100,"pageNo":1,"totalCount":0}}}
                """;

        // when & then: 빈 목록
        assertThat(client.parse(body, 2027, 4)).isEmpty();
    }

    // 제헌절처럼 쉬지 않는 기념일도 온다. 공휴일로 잘못 보면 휴가 차감 일수가 줄어든다
    @Test
    void 공휴일이_아닌_특일은_holiday_false로_읽는다() {
        // given: isHoliday 가 "N" 인 제헌절
        String body = """
                {"response":{"header":{"resultCode":"00"},"body":{"items":{"item":
                {"dateName":"제헌절","isHoliday":"N","locdate":20270717}},"totalCount":1}}}
                """;

        // when & then: holiday=false 로 읽는다
        assertThat(client.parse(body, 2027, 7)).singleElement()
                .extracting(HolidayApiClient.HolidayItem::holiday).isEqualTo(false);
    }

    // _type=json 을 줘도 키 오류 등은 XML 로 온다. 빈 목록으로 넘기면 공휴일이 조용히 사라진다
    @Test
    void 오류가_XML로_오면_예외를_던진다() {
        // given: 서비스 키 미등록 오류가 XML 로 온 응답
        String body = "<OpenAPI_ServiceResponse><cmmMsgHeader><errMsg>SERVICE ERROR</errMsg>"
                + "<returnReasonCode>30</returnReasonCode><returnAuthMsg>SERVICE_KEY_IS_NOT_REGISTERED_ERROR"
                + "</returnAuthMsg></cmmMsgHeader></OpenAPI_ServiceResponse>";

        // when & then: "JSON 아님" 공휴일 API 예외
        assertThatThrownBy(() -> client.parse(body, 2027, 1))
                .isInstanceOf(HolidayApiException.class)
                .hasMessageContaining("JSON 아님");
    }

    // JSON 이어도 호출 한도 초과 같은 오류는 resultCode 로만 알 수 있다
    @Test
    void resultCode가_00이_아니면_예외를_던진다() {
        // given: resultCode 22(호출 한도 초과) 응답
        String body = """
                {"response":{"header":{"resultCode":"22","resultMsg":"LIMITED NUMBER OF SERVICE REQUESTS EXCEEDS ERROR."}}}
                """;

        // when & then: 문구에 resultCode=22 가 담긴 예외
        assertThatThrownBy(() -> client.parse(body, 2027, 1))
                .isInstanceOf(HolidayApiException.class)
                .hasMessageContaining("resultCode=22");
    }

    /** 공공데이터포털 키는 +, /, = 를 담는다. 그대로 넣으면 '+' 가 공백으로 해석돼 키 오류가 난다. 월은 두 자리로 보낸다. */
    @Test
    void 서비스_키의_더하기_슬래시_등호는_퍼센트_인코딩된다() {
        // when: 특수문자가 든 키로 2027년 3월 요청 주소를 만든다
        URI uri = 클라이언트("ab+cd/ef==").buildUri(2027, 3);

        // then: 키는 %2B·%2F·%3D 로, 연·월(03)·JSON 형식이 붙은 getRestDeInfo 주소다
        assertThat(uri.toString())
                .contains("serviceKey=ab%2Bcd%2Fef%3D%3D")
                .contains("solYear=2027")
                .contains("solMonth=03")
                .contains("_type=json")
                .startsWith(BASE + "/getRestDeInfo?");
    }

    // 호출 주소를 서버 로그에 남기므로 키가 로그 파일에 그대로 남으면 안 된다
    @Test
    void 로그용_URL은_서비스_키를_가린다() {
        // given: 키가 든 요청 주소
        URI uri = 클라이언트("secret-key-value").buildUri(2027, 3);

        // when & then: 로그용 문자열에서는 키가 **** 로 가려진다
        assertThat(HolidayApiClient.mask(uri)).contains("serviceKey=****").doesNotContain("secret-key-value");
    }

    // --- 실제 HTTP 호출(가짜 서버) ---

    // 파서·주소 테스트가 따로 통과해도 실제 호출 경로에서 그 주소로 GET 하고 결과를 넘기는지 한 번 이어서 본다
    @Test
    void 월별_조회는_인코딩된_키로_요청하고_응답을_목록으로_돌려준다() {
        // given: 가짜 서버가 인코딩된 키 주소로 온 GET 에 대체공휴일 한 건을 준다
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HolidayApiClient client = new HolidayApiClient(new HolidayApiProperties(BASE, "ab+cd/ef=="), builder.build());
        server.expect(requestTo(client.buildUri(2027, 5)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},"body":{"items":{"item":
                        {"dateName":"대체공휴일(노동절)","isHoliday":"Y","locdate":20270503}},"totalCount":1}}}
                        """, MediaType.APPLICATION_JSON));

        // when: 2027년 5월을 조회한다
        List<HolidayApiClient.HolidayItem> items = client.fetchMonth(2027, 5);

        // then: 한 건을 돌려주고, 기대한 요청이 실제로 왔다
        assertThat(items).containsExactly(
                new HolidayApiClient.HolidayItem(LocalDate.of(2027, 5, 3), "대체공휴일(노동절)", true));
        server.verify();
    }

    // 동기화 서비스는 HolidayApiException 만 잡아 기록한다. 라이브러리 예외가 그대로 새면 동기화가 엉뚱하게 실패한다
    @Test
    void 서버_오류_응답이면_공휴일_API_예외로_바꿔_던진다() {
        // given: 가짜 서버가 500 을 준다
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HolidayApiClient client = new HolidayApiClient(new HolidayApiProperties(BASE, "key"), builder.build());
        server.expect(requestTo(client.buildUri(2027, 1))).andRespond(withServerError());

        // when & then: "응답 코드 500" 이 담긴 공휴일 API 예외
        assertThatThrownBy(() -> client.fetchMonth(2027, 1))
                .isInstanceOf(HolidayApiException.class)
                .hasMessage("공휴일 API 호출 실패(2027-1): 응답 코드 500");
    }

    /**
     * 연결 오류 원문에는 "I/O error on GET request for ...serviceKey=..." 처럼 키가 든 주소가 들어 있어
     * 수동 동기화 화면에 키가 보였다(SEC-L23). 문구는 "연결하지 못함"만 쓰고 원문은 원인으로만 남긴다.
     */
    @Test
    void 연결에_실패하면_공휴일_API_예외로_바꾸고_문구에_요청_주소와_서비스_키를_넣지_않는다() {
        // given: 가짜 서버 호출이 읽기 시간 초과로 실패한다
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HolidayApiClient client = new HolidayApiClient(new HolidayApiProperties(BASE, "secret-key"), builder.build());
        server.expect(requestTo(client.buildUri(2027, 2)))
                .andRespond(withException(new SocketTimeoutException("Read timed out")));

        // when & then: 문구는 정확히 "…: 연결하지 못함"(주소·키 없음), 원래 예외는 원인으로 붙어 있다
        assertThatThrownBy(() -> client.fetchMonth(2027, 2))
                .isInstanceOf(HolidayApiException.class)
                .hasMessage("공휴일 API 호출 실패(2027-2): 연결하지 못함")
                .satisfies(ex -> assertThat(ex.getCause()).isNotNull()); // 원문은 원인으로 남아 서버 로그에서 본다
    }

    // 이 API 는 키 오류도 HTTP 200 으로 줄 수 있다. 상태 코드만 보면 성공으로 착각한다
    @Test
    void HTTP_200이어도_resultCode가_오류면_예외를_던진다() {
        // given: 가짜 서버가 200 과 resultCode 30(키 미등록)을 준다
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HolidayApiClient client = new HolidayApiClient(new HolidayApiProperties(BASE, "key"), builder.build());
        server.expect(requestTo(client.buildUri(2027, 3))).andRespond(withSuccess(
                "{\"response\":{\"header\":{\"resultCode\":\"30\",\"resultMsg\":\"SERVICE_KEY_IS_NOT_REGISTERED_ERROR\"}}}",
                MediaType.APPLICATION_JSON));

        // when & then: resultCode=30 이 담긴 공휴일 API 예외
        assertThatThrownBy(() -> client.fetchMonth(2027, 3))
                .isInstanceOf(HolidayApiException.class)
                .hasMessageContaining("resultCode=30");
    }

    // 키가 없으면 동기화를 "건너뜀"으로 남겨야 한다(개발 문서 9장). 공백만 있는 키도 없는 것으로 봐야 매일 실패가 쌓이지 않는다
    @Test
    void 키가_비어_있으면_설정되지_않은_것으로_본다() {
        // when & then: 빈 키·공백 키는 미설정, 값이 있으면 설정됨
        assertThat(클라이언트("").isConfigured()).isFalse();
        assertThat(클라이언트("  ").isConfigured()).isFalse();
        assertThat(클라이언트("key").isConfigured()).isTrue();
    }

    // 주어진 서비스 키를 쓰는 클라이언트(실제 네트워크용 RestClient, 이 테스트들에서는 호출하지 않는다)
    private static HolidayApiClient 클라이언트(String key) {
        return new HolidayApiClient(new HolidayApiProperties(BASE, key), RestClient.create());
    }
}
