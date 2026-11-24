package com.company.leave.excel;

import java.util.HashMap;
import java.util.Map;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.PrintSetup;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * 내보내는 엑셀의 공통 모양. 연차현황표 엑셀(report/LeaveReportService, 사용자가 준 양식 "연차_사용현황_2026.xlsx")의
 * 글꼴·색·테두리·윗부분·인쇄 설정을 사용자 엑셀(employee/EmployeeExcelService)도 그대로 쓰게 모아 둔다.
 * <ul>
 *   <li>글꼴 맑은 고딕. A열과 1행은 비워 두고 B열부터 쓴다. 2행 큰 제목(16pt 남색 굵게), 3행 부제·기준일과 파란 굵은 아래 선</li>
 *   <li>머리줄은 남색 바탕 흰 굵은 글씨, 표 칸은 상하좌우 가는 선(양식의 선 색), 줄은 흰색/옅은 회색을 번갈아 칠한다</li>
 *   <li>표 바깥 테두리는 조금 진한 선({@link #outline}). 틀 고정·자동 필터는 걸지 않는다</li>
 *   <li>A4 가로, 너비를 쪽 수에 맞춤, 머리말(파일·시트·인쇄일)·꼬리말(쪽 번호·사내 한정), 화면 눈금선은 보이고 인쇄에는 넣지 않음</li>
 * </ul>
 * 규칙: docs/decisions/2026-10-27-report-excel-format.md. 같은 조합의 서식·글꼴은 한 번만 만든다(엑셀 서식 수 한도).
 */
public final class ExcelLook {

    public static final String FONT_NAME = "맑은 고딕";
    public static final int NAVY = 0x0E1D36;
    public static final int INK = 0x11203A;
    public static final int GRAY = 0x6B7A90;
    public static final int BLUE = 0x1F5FD6;
    public static final int WHITE = 0xFFFFFF;
    /** 번갈아 칠하는 줄 바탕 */
    public static final int BAND = 0xF7F9FC;
    /** 표 칸 선(옅은 회색) */
    public static final int ROW_LINE = 0xD5DCE6;
    /** 묶음 끝 줄·표 바깥 선(진한 회색) */
    public static final int GROUP_LINE = 0x7F8FA6;
    /** 연차현황표 사용일 칸 선(파랑) */
    public static final int DAY_LINE = 0x9FB8DE;

    /** 날짜 서식(2026-11-24) */
    public static final String DATE = "yyyy\\-mm\\-dd";
    /** 3행 왼쪽 부제 */
    public static final String SUBTITLE = "연차ON 내보내기";
    /** 첫 칸(B열). A열은 여백 */
    public static final int FIRST_COL = 1;
    /** 2행(제목)·3행(부제·기준일) 다음의 첫 빈 줄 번호(0부터) */
    public static final int AFTER_TOP_ROW = 3;
    /** A열 너비(글자 수) */
    public static final double MARGIN_WIDTH = 2;
    public static final double ROW_HEIGHT = 15;
    public static final double HEADER_HEIGHT = 19.5;

    private final XSSFWorkbook wb;
    private final Map<String, XSSFCellStyle> styles = new HashMap<>();
    private final Map<String, XSSFFont> fonts = new HashMap<>();
    /** 표 바깥 칸용 복사본: "원래 서식 번호/바깥 변" → 서식 */
    private final Map<String, XSSFCellStyle> edges = new HashMap<>();

    public ExcelLook(XSSFWorkbook wb) {
        this.wb = wb;
    }

    // --- 자주 쓰는 서식(키가 같으면 같은 서식) ---

    /** 2행 큰 제목: 양식(12pt)보다 크게 16pt */
    public CellStyle title() {
        return style("title", font(true, 16, NAVY), null, Line.TITLE_NONE, HorizontalAlignment.GENERAL, 0, null);
    }

    /** 3행 왼쪽 부제(파란 굵은 아래 선) */
    public CellStyle subtitle() {
        return style("subtitle", font(false, 9, GRAY), null, Line.TITLE, HorizontalAlignment.GENERAL, 0, null);
    }

    /** 3행 부제와 기준일 사이 칸(아래 선만) */
    public CellStyle underline() {
        return style("underline", font(false, 10, INK), null, Line.TITLE, HorizontalAlignment.GENERAL, 0, null);
    }

    /** 3행 오른쪽 기준일(오른쪽 맞춤) */
    public CellStyle asOf() {
        return style("asOf", font(false, 9, GRAY), null, Line.TITLE, HorizontalAlignment.RIGHT, 0, null);
    }

    /** 머리줄: 남색 바탕, 흰 굵은 글씨, 가운데 */
    public CellStyle header() {
        return style("header", font(true, 10, WHITE), NAVY, Line.HEADER, HorizontalAlignment.CENTER, 0, null);
    }

    /** 표 밖 안내 글(9pt 회색) */
    public CellStyle note() {
        return style("note", font(false, 9, GRAY), null, Line.TITLE_NONE, HorizontalAlignment.GENERAL, 0, null);
    }

    /** 표 칸 글자(가운데) */
    public CellStyle text(boolean band, boolean end) {
        return tableCell("text", font(false, 10, INK), band, end, HorizontalAlignment.CENTER, 0, null);
    }

    /** 표 칸 글자(왼쪽, 한 칸 들여): 이메일·부서 경로처럼 긴 글 */
    public CellStyle textLeft(boolean band, boolean end) {
        return tableCell("textLeft", font(false, 10, INK), band, end, HorizontalAlignment.LEFT, 1, null);
    }

    /** 표 칸 이름(굵게, 가운데) */
    public CellStyle name(boolean band, boolean end) {
        return tableCell("name", font(true, 10, INK), band, end, HorizontalAlignment.CENTER, 0, null);
    }

    /** 표 칸 날짜(가운데, yyyy-mm-dd) */
    public CellStyle date(boolean band, boolean end) {
        return tableCell("date", font(false, 10, INK), band, end, HorizontalAlignment.CENTER, 0, DATE);
    }

    /**
     * 표 칸: band 면 옅은 회색 바탕, end(묶음 마지막 줄)면 아래 선을 진하게. 키는 key + band + end.
     */
    public CellStyle tableCell(String key, XSSFFont font, boolean band, boolean end, HorizontalAlignment align,
                               int indent, String format) {
        return style(key + band + end, font, band ? BAND : null, end ? Line.GROUP_END : Line.ROW, align, indent,
                format);
    }

    public XSSFCellStyle style(String key, XSSFFont font, Integer fill, Line line, HorizontalAlignment align,
                               int indent, String format) {
        return styles.computeIfAbsent(key, k -> {
            XSSFCellStyle s = wb.createCellStyle();
            s.setFont(font);
            if (fill != null) {
                s.setFillForegroundColor(color(fill));
                s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            }
            line.apply(s);
            s.setAlignment(align);
            s.setVerticalAlignment(align == HorizontalAlignment.GENERAL ? VerticalAlignment.BOTTOM
                    : VerticalAlignment.CENTER);
            s.setIndention((short) indent);
            if (format != null) {
                s.setDataFormat(wb.createDataFormat().getFormat(format));
            }
            return s;
        });
    }

    public XSSFFont font(boolean bold, int points, int rgb) {
        return fonts.computeIfAbsent(bold + "/" + points + "/" + rgb, k -> {
            XSSFFont f = wb.createFont();
            f.setFontName(FONT_NAME);
            f.setFontHeightInPoints((short) points);
            f.setBold(bold);
            f.setColor(color(rgb));
            return f;
        });
    }

    // --- 시트 꾸미기 ---

    /**
     * 윗부분: 1행 좁은 빈 줄, 2행 큰 제목, 3행 왼쪽 부제 · 오른쪽 기준일 글(asOfCol 칸)과 그 사이 파란 굵은 아래 선.
     */
    public void top(Sheet sheet, String title, int asOfCol, String asOfText) {
        row(sheet, 0, 9.75);
        styled(row(sheet, 1, 27).createCell(FIRST_COL), title()).setCellValue(title);
        Row sub = row(sheet, 2, ROW_HEIGHT);
        styled(sub.createCell(FIRST_COL), subtitle()).setCellValue(SUBTITLE);
        for (int c = FIRST_COL + 1; c < asOfCol; c++) {
            styled(sub.createCell(c), underline());
        }
        styled(sub.createCell(asOfCol), asOf()).setCellValue(asOfText);
    }

    /**
     * 표(머리줄부터 마지막 줄까지) 바깥 테두리를 조금 진한 선(묶음 끝과 같은 색)으로 그어 표끼리 구분되게 한다.
     * 바깥 칸의 서식을 그 변만 바꾼 복사본으로 갈아 끼운다(안쪽 선은 그대로).
     */
    public void outline(Sheet sheet, int firstRow, int lastRow, int firstCol, int lastCol) {
        for (int r = firstRow; r <= lastRow; r++) {
            Row row = sheet.getRow(r) != null ? sheet.getRow(r) : sheet.createRow(r);
            for (int c = firstCol; c <= lastCol; c++) {
                boolean top = r == firstRow;
                boolean bottom = r == lastRow;
                boolean left = c == firstCol;
                boolean right = c == lastCol;
                if (!top && !bottom && !left && !right) {
                    continue;
                }
                Cell cell = row.getCell(c) != null ? row.getCell(c) : row.createCell(c);
                XSSFCellStyle base = (XSSFCellStyle) cell.getCellStyle();
                String key = base.getIndex() + "/" + top + bottom + left + right;
                cell.setCellStyle(edges.computeIfAbsent(key, k -> {
                    XSSFCellStyle s = wb.createCellStyle();
                    s.cloneStyleFrom(base);
                    if (top) {
                        s.setBorderTop(BorderStyle.THIN);
                        s.setTopBorderColor(color(GROUP_LINE));
                    }
                    if (bottom) {
                        s.setBorderBottom(BorderStyle.THIN);
                        s.setBottomBorderColor(color(GROUP_LINE));
                    }
                    if (left) {
                        s.setBorderLeft(BorderStyle.THIN);
                        s.setLeftBorderColor(color(GROUP_LINE));
                    }
                    if (right) {
                        s.setBorderRight(BorderStyle.THIN);
                        s.setRightBorderColor(color(GROUP_LINE));
                    }
                    return s;
                }));
            }
        }
    }

    /**
     * A4 가로, 너비 pagesWide 쪽에 맞춤, 머리말(파일·시트·인쇄일)·꼬리말(쪽 번호·사내 한정).
     * 화면에는 눈금선을 보인다(빈 칸에도 칸 선이 보이게). 인쇄에는 넣지 않는다.
     */
    public static void page(XSSFWorkbook wb, Sheet sheet, int lastCol, int lastRow, int pagesWide) {
        sheet.setDisplayGridlines(true);
        sheet.setPrintGridlines(false);
        sheet.setFitToPage(true);
        PrintSetup ps = sheet.getPrintSetup();
        ps.setPaperSize(PrintSetup.A4_PAPERSIZE);
        ps.setLandscape(true);
        ps.setFitWidth((short) pagesWide);
        ps.setFitHeight((short) 0);
        sheet.setMargin(Sheet.LeftMargin, 0.4);
        sheet.setMargin(Sheet.RightMargin, 0.4);
        sheet.setMargin(Sheet.TopMargin, 1);
        sheet.setMargin(Sheet.BottomMargin, 1);
        sheet.setMargin(Sheet.HeaderMargin, 0.5);
        sheet.setMargin(Sheet.FooterMargin, 0.5);
        sheet.getHeader().setLeft("&8&K6B7A90&F");
        sheet.getHeader().setCenter("&8&K6B7A90&A");
        sheet.getHeader().setRight("&8&K6B7A90인쇄일 &D");
        sheet.getFooter().setCenter("&8&K6B7A90&P / &N");
        sheet.getFooter().setRight("&8&K6B7A90사내 한정");
        wb.setPrintArea(wb.getSheetIndex(sheet), 0, lastCol, 0, lastRow);
    }

    public static Row row(Sheet sheet, int r, double height) {
        Row row = sheet.getRow(r) != null ? sheet.getRow(r) : sheet.createRow(r);
        row.setHeightInPoints((float) height);
        return row;
    }

    public static Cell styled(Cell cell, CellStyle style) {
        cell.setCellStyle(style);
        return cell;
    }

    /** 열 너비(글자 수) */
    public static void width(Sheet sheet, int col, double chars) {
        sheet.setColumnWidth(col, (int) Math.round(chars * 256));
    }

    /** 엑셀 글자 폭 어림: 한글 등 넓은 글자 2, 그 외 1. 한글은 autoSizeColumn 이 좁게 잡는다 */
    public static double displayWidth(String s) {
        return s.codePoints().mapToDouble(cp -> cp > 0x2E80 ? 2 : 1).sum();
    }

    public static XSSFColor color(int rgb) {
        return new XSSFColor(new byte[] {(byte) (rgb >> 16), (byte) (rgb >> 8), (byte) rgb}, null);
    }

    /**
     * 양식의 테두리. 3행 아래 선 말고는 모두 상하좌우 가는 선이고, 양식의 선 색을 쓴다(아래 선 색이 양식과 같다:
     * 머리줄 남색, 표 줄 옅은 회색, 묶음 끝 진한 회색, 사용일 칸 파랑).
     */
    public enum Line {
        /** 선 없음 */
        TITLE_NONE,
        /** 3행 아래 파란 굵은 선 */
        TITLE,
        /** 머리줄: 아래 남색, 위·좌우 옅은 회색 */
        HEADER,
        /** 표 칸: 네 변 옅은 회색 */
        ROW,
        /** 묶음 마지막 줄: 아래 진한 회색, 위·좌우 옅은 회색 */
        GROUP_END,
        /** 연차현황표 사용일 칸: 네 변 파랑 */
        DAY;

        void apply(XSSFCellStyle s) {
            switch (this) {
                case TITLE_NONE -> { }
                case TITLE -> bottom(s, BorderStyle.MEDIUM, BLUE);
                case HEADER -> grid(s, ROW_LINE, NAVY);
                case ROW -> grid(s, ROW_LINE, ROW_LINE);
                case GROUP_END -> grid(s, ROW_LINE, GROUP_LINE);
                case DAY -> grid(s, DAY_LINE, DAY_LINE);
            }
        }

        private static void bottom(XSSFCellStyle s, BorderStyle style, int rgb) {
            s.setBorderBottom(style);
            s.setBottomBorderColor(color(rgb));
        }

        /** 위·좌우는 sides 색, 아래는 bottom 색의 가는 선 */
        private static void grid(XSSFCellStyle s, int sides, int bottom) {
            s.setBorderTop(BorderStyle.THIN);
            s.setTopBorderColor(color(sides));
            s.setBorderLeft(BorderStyle.THIN);
            s.setLeftBorderColor(color(sides));
            s.setBorderRight(BorderStyle.THIN);
            s.setRightBorderColor(color(sides));
            bottom(s, BorderStyle.THIN, bottom);
        }
    }
}
