package com.company.leave.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import org.apache.poi.poifs.crypt.CipherAlgorithm;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.HashAlgorithm;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 엑셀 파일 암호화({@link ExcelEncryption}): 오피스 Agile 방식(AES-256, SHA-512)으로 감싸 비밀번호 없이는 열 수 없고,
 * 맞는 비밀번호로는 원래 내용 그대로 열린다. 새 의존성 없이(POI 5.4.0 + JDK) 동작해야 한다.
 * <p>근거: docs/decisions/2026-10-30-encrypted-excel-export.md(엑셀 파일 자체에 비밀번호).
 */
@DisplayName("엑셀 파일 암호화")
class ExcelEncryptionTest {

    private static final String PASSWORD = "Abc23defGHJk";

    // 기본 규칙: 걸어 둔 비밀번호로 풀면 원래 파일과 한 글자도 다르지 않아야 한다(엑셀 내용 테스트가 그대로 유효하다).
    @Test
    @DisplayName("맞는 비밀번호로 풀면 원래 엑셀이 그대로 나온다")
    void correctPasswordDecryptsToOriginalWorkbook() throws Exception {
        // given: 시트 하나짜리 xlsx
        byte[] xlsx = xlsxWithText("연차 내용");

        // when: 비밀번호를 걸었다가 같은 비밀번호로 푼다
        byte[] restored = ExcelEncryption.decrypt(ExcelEncryption.encrypt(xlsx, PASSWORD), PASSWORD);

        // then: 바이트가 같고, 엑셀로 열면 내용이 보인다
        assertThat(restored).isEqualTo(xlsx);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(restored))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("연차 내용");
        }
    }

    // 비밀번호 없이 열리면 암호화가 아니다. 감싼 파일은 xlsx(zip)가 아니라 그대로는 엑셀로 읽히지 않아야 한다.
    @Test
    @DisplayName("비밀번호를 건 파일은 그대로는 엑셀로 열리지 않는다")
    void encryptedFileDoesNotOpenAsPlainExcel() throws Exception {
        // given: 비밀번호를 건 파일
        byte[] encrypted = ExcelEncryption.encrypt(xlsxWithText("비밀"), PASSWORD);

        // when & then: zip 이 아니라 OLE2 상자이고, xlsx 로 열면 실패한다
        assertThat(FileMagic.valueOf(encrypted)).isEqualTo(FileMagic.OLE2);
        assertThatThrownBy(() -> new XSSFWorkbook(new ByteArrayInputStream(encrypted)))
                .isInstanceOf(RuntimeException.class);
        // then: 평문 내용이 파일 안에 그대로 보이지 않는다
        assertThat(new String(encrypted, StandardCharsets.ISO_8859_1)).doesNotContain("xl/worksheets");
    }

    // 틀린 비밀번호로 열리면 안 된다. 대소문자 한 글자만 달라도 막혀야 한다.
    @Test
    @DisplayName("틀린 비밀번호로는 풀리지 않는다")
    void wrongPasswordDoesNotDecrypt() throws Exception {
        // given: 비밀번호를 건 파일
        byte[] encrypted = ExcelEncryption.encrypt(xlsxWithText("비밀"), PASSWORD);

        // when & then: 대소문자 하나 다른 비밀번호·빈 비밀번호 모두 실패
        assertThatThrownBy(() -> ExcelEncryption.decrypt(encrypted, "abc23defGHJk"))
                .isInstanceOf(GeneralSecurityException.class);
        assertThatThrownBy(() -> ExcelEncryption.decrypt(encrypted, ""))
                .isInstanceOf(GeneralSecurityException.class);
    }

    // 엑셀 2010 이후의 기본 방식(Agile, AES-256, SHA-512)이어야 엑셀·LibreOffice 가 비밀번호를 묻고 연다. 약한 방식으로 바뀌지 않게 본다.
    @Test
    @DisplayName("Agile AES-256 SHA-512 방식으로 건다")
    void encryptsWithAgileAes256Sha512() throws Exception {
        // given: 비밀번호를 건 파일
        byte[] encrypted = ExcelEncryption.encrypt(xlsxWithText("비밀"), PASSWORD);

        // when: 파일 안의 암호화 정보를 읽는다
        try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(encrypted))) {
            EncryptionInfo info = new EncryptionInfo(fs);

            // then: Agile, AES-256, SHA-512, 키 만들기 반복 100,000번
            assertThat(info.getEncryptionMode()).isEqualTo(EncryptionMode.agile);
            assertThat(info.getHeader().getCipherAlgorithm()).isEqualTo(CipherAlgorithm.aes256);
            assertThat(info.getHeader().getHashAlgorithm()).isEqualTo(HashAlgorithm.sha512);
            assertThat(info.getVerifier().getSpinCount()).isEqualTo(100_000);
        }
    }

    // 가져오기는 이 판단으로 "암호를 풀고 올려 주세요"를 띄운다. 평범한 xlsx·엉뚱한 파일을 암호 파일로 보면 안내가 틀린다.
    @Test
    @DisplayName("암호 파일만 암호 파일로 알아본다")
    void detectsOnlyEncryptedFilesAsEncrypted() throws Exception {
        // given: 암호 건 파일, 평범한 xlsx, 글자 파일, 빈 OLE2 상자(옛 .xls 처럼 EncryptedPackage 가 없음)
        byte[] xlsx = xlsxWithText("평문");
        byte[] encrypted = ExcelEncryption.encrypt(xlsx, PASSWORD);
        byte[] text = "이메일,이름".getBytes(StandardCharsets.UTF_8);
        byte[] plainOle2;
        try (POIFSFileSystem fs = new POIFSFileSystem(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            fs.writeFilesystem(out);
            plainOle2 = out.toByteArray();
        }

        // when & then: 암호 건 파일만 true
        assertThat(ExcelEncryption.isEncrypted(encrypted)).isTrue();
        assertThat(ExcelEncryption.isEncrypted(xlsx)).isFalse();
        assertThat(ExcelEncryption.isEncrypted(text)).isFalse();
        assertThat(ExcelEncryption.isEncrypted(plainOle2)).isFalse();
    }

    /** 첫 칸에 글자 하나를 쓴 xlsx */
    static byte[] xlsxWithText(String text) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("시트").createRow(0).createCell(0).setCellValue(text);
            wb.write(out);
            return out.toByteArray();
        }
    }
}
