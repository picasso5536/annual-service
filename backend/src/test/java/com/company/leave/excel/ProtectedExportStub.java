package com.company.leave.excel;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.leave.excel.ProtectedExportService.ProtectedFile;
import java.util.function.Supplier;

/**
 * 권한·범위 테스트용 가짜 {@link ProtectedExportService}: 사유·받는 사람 검사, 암호화, 메일을 건너뛰고 엑셀 만들기를 그대로 불러
 * 그 바이트를 돌려준다. 컨트롤러가 범위·고른 대상을 엑셀 서비스에 제대로 넘기는지만 볼 때 쓴다(검사 자체는 ProtectedExportServiceTest).
 */
public final class ProtectedExportStub {

    /** 가짜가 돌려주는 "보낸 메일 주소"(일부 가림) */
    public static final String MASKED = "us***@company.com";

    private ProtectedExportStub() {
    }

    public static ProtectedExportService passThrough() {
        ProtectedExportService service = mock(ProtectedExportService.class);
        when(service.export(any(), any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            Supplier<byte[]> build = inv.getArgument(5);
            return new ProtectedFile(build.get(), MASKED);
        });
        return service;
    }
}
