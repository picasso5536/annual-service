package com.company.leave.common.text;

/**
 * 관리자가 정한 이름(휴가 종류·휴직 종류 등) 바로 뒤에 붙는 조사를 받침에 맞춰 고른다.
 * 이름이 한글 음절로 끝나지 않으면(영문·숫자·괄호 등) 받침을 알 수 없으므로 "은(는)"처럼 둘 다 적는다.
 * "대체휴일는"처럼 받침과 어긋난 안내가 나가지 않게 하려고 만들었다(2026-11-24). 와/과 는 자동 작업 시각 겹침 안내
 * ("공휴일 동기화(매일 00:10)와 같은 시각에")에 쓴다({@link #comitativeAfterLabel}).
 */
public final class KoreanParticles {

    private static final char FIRST_SYLLABLE = 0xAC00;
    private static final char LAST_SYLLABLE = 0xD7A3;
    /** 종성 ㄹ 의 번호(받침 없음 0 기준) */
    private static final int RIEUL = 8;

    private KoreanParticles() {
    }

    /** 이름 + "은/는" */
    public static String topic(String name) {
        return name + pick(name, "은", "는", "은(는)");
    }

    /** 이름 + "이/가" */
    public static String subject(String name) {
        return name + pick(name, "이", "가", "이(가)");
    }

    /** 이름 + "으로/로": 받침이 없거나 ㄹ 받침이면 "로" */
    public static String instrumental(String name) {
        int coda = coda(name);
        if (coda < 0) {
            return name + "(으)로";
        }
        return name + (coda == 0 || coda == RIEUL ? "로" : "으로");
    }

    /** 이름 + "와/과": 받침이 있으면(ㄹ 받침 포함) 과, 없으면 와 */
    public static String comitative(String name) {
        return name + pick(name, "과", "와", "와(과)");
    }

    /**
     * "이름(덧붙임)" 꼴 이름표 + "와/과". 끝의 괄호가 시각 같은 덧붙임이면 조사는 괄호 앞 말에 맞춘다
     * (괄호 안은 읽지 않는다): "공휴일 동기화(매일 00:10)" → "공휴일 동기화(매일 00:10)와",
     * "자동 백업(매일 02:00)" → "자동 백업(매일 02:00)과". 괄호가 없으면 {@link #comitative} 와 같다.
     * <p>자동 작업 이름표에만 쓴다. 관리자가 정한 이름(예: "장기 휴직(개월)")은 괄호가 이름의 일부라 다른 조사처럼
     * 둘 다 적는 규칙을 따른다({@link #comitative}).
     */
    public static String comitativeAfterLabel(String label) {
        String base = label;
        if (label != null && label.endsWith(")")) {
            int open = label.lastIndexOf('(');
            if (open > 0) {
                base = label.substring(0, open).stripTrailing();
            }
        }
        return label + pick(base, "과", "와", "와(과)");
    }

    private static String pick(String name, String withCoda, String withoutCoda, String unknown) {
        int coda = coda(name);
        if (coda < 0) {
            return unknown;
        }
        return coda == 0 ? withoutCoda : withCoda;
    }

    /** 마지막 글자의 종성 번호(0 = 받침 없음), 한글 음절이 아니면 -1 */
    private static int coda(String name) {
        if (name == null || name.isEmpty()) {
            return -1;
        }
        char last = name.charAt(name.length() - 1);
        if (last < FIRST_SYLLABLE || last > LAST_SYLLABLE) {
            return -1;
        }
        return (last - FIRST_SYLLABLE) % 28;
    }
}
