package com.company.leave.excel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import org.apache.poi.poifs.crypt.ChainingMode;
import org.apache.poi.poifs.crypt.CipherAlgorithm;
import org.apache.poi.poifs.crypt.Decryptor;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.crypt.HashAlgorithm;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

/**
 * 엑셀(xlsx) 파일에 여는 비밀번호를 건다 = 오피스 "Agile" 암호화(엑셀 2010 이후의 "암호 설정"과 같은 방식)다.
 * <p>값: AES-256(CBC) + SHA-512, 키는 비밀번호에서 SHA-512 를 100,000번 돌려 만든다(POI 기본 횟수, 엑셀과 같다).
 * POI 5.4.0 과 JDK 기본 암호 모듈만 쓴다(BouncyCastle 없음). 만든 파일은 바깥이 OLE2(옛 오피스 상자) 형식이고 안에
 * 암호화한 xlsx 가 "EncryptedPackage" 로 들어 있어, 엑셀·LibreOffice 는 열 때 비밀번호를 묻는다.
 * <p>엑셀 내용은 기존 서비스(LeaveReportService·EmployeeExcelService)가 그대로 만들고 여기서는 바깥만 감싼다.
 */
public final class ExcelEncryption {

    private ExcelEncryption() {
    }

    /** xlsx 바이트를 비밀번호로 감싼 파일 바이트로 바꾼다. */
    public static byte[] encrypt(byte[] xlsx, String password) throws IOException, GeneralSecurityException {
        EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile, CipherAlgorithm.aes256, HashAlgorithm.sha512,
                -1, -1, ChainingMode.cbc);
        Encryptor encryptor = info.getEncryptor();
        encryptor.confirmPassword(password);
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            try (OutputStream os = encryptor.getDataStream(fs)) {
                os.write(xlsx);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(xlsx.length + 16 * 1024);
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }

    /**
     * 비밀번호로 풀어 원래 xlsx 바이트를 돌려준다. 비밀번호가 틀리면 {@link GeneralSecurityException}.
     * 서비스는 쓰지 않고(파일을 푸는 기능은 만들지 않는다) 테스트가 만든 파일을 확인할 때 쓴다.
     */
    static byte[] decrypt(byte[] encrypted, String password) throws IOException, GeneralSecurityException {
        try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(encrypted))) {
            Decryptor decryptor = Decryptor.getInstance(new EncryptionInfo(fs));
            if (!decryptor.verifyPassword(password)) {
                throw new GeneralSecurityException("비밀번호가 맞지 않습니다.");
            }
            try (InputStream in = decryptor.getDataStream(fs)) {
                return in.readAllBytes();
            }
        }
    }

    /**
     * 암호가 걸린 오피스 파일인지. 바깥이 OLE2 이고 안에 "EncryptedPackage" 가 있으면 그렇다(옛 .xls 도 OLE2 지만 이 항목이 없다).
     * 가져오기에서 "암호를 풀고 올려 주세요"를 알리려고 쓴다. 읽을 수 없는 파일이면 false.
     */
    public static boolean isEncrypted(byte[] file) {
        try {
            if (FileMagic.valueOf(file) != FileMagic.OLE2) {
                return false;
            }
            try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(file))) {
                return fs.getRoot().hasEntry(Decryptor.DEFAULT_POIFS_ENTRY);
            }
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }
}
