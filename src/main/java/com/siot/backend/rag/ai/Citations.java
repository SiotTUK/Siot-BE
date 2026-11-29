package com.siot.backend.rag.ai;

import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * CB-17: 모델에게 넘기는 근거 조각 표시와, 답변에 새어 나온 내부 번호 지우기.
 * 사용자는 "[1]" 같은 검색 결과 번호가 무엇인지 알 수 없으므로, 근거는 문서 이름·쪽으로만 가리킨다.
 */
public final class Citations {

    /** "[1]", "[1, 2]", "[1][3]", "[2-3]", "【1】" 같은 조각 번호 */
    private static final Pattern PASSAGE_NUMBER =
            Pattern.compile("[ \\t]*(?:\\[\\s*\\d{1,2}(?:\\s*[,，、\\-–~]\\s*\\d{1,2})*\\s*]|【\\s*\\d{1,2}\\s*】)");

    /**
     * 답변 끝에 모델이 붙인 출처 줄 ("출처: …", "Source: …", "来源：…", "Nguồn: …", 굵게·목록 기호 포함).
     * 앱이 답변 아래에 출처를 따로 보여 주므로 같은 출처가 두 번 보이지 않게 지운다.
     */
    private static final Pattern SOURCE_LINE = Pattern.compile(
            "(?i)^[ \\t]*[*_>\\-•]*[ \\t]*[*_]*"
                    + "(?:출처|참고\\s*자료|sources?|references?|来源|出处|參考資料|参考资料|nguồn(?:\\s+tham\\s+khảo)?)"
                    + "[*_]*[ \\t]*[:：].*$");

    private Citations() {
    }

    /** 모델에게 넘기는 근거 조각 머리말. 번호 대신 문서 이름과 쪽 (모델이 번호를 따라 쓰지 않도록) */
    public static String label(RetrievedChunk chunk) {
        StringBuilder label = new StringBuilder("--- 「")
                .append(chunk.documentName() == null ? "자료" : chunk.documentName()).append("」");
        String pages = pages(chunk.pageStart(), chunk.pageEnd());
        if (pages != null) {
            label.append(" p.").append(pages);
        }
        return label.append(" ---").toString();
    }

    /** "12", "12-13", 쪽 정보가 없으면 null */
    public static String pages(Integer start, Integer end) {
        if (start == null) {
            return null;
        }
        return end == null || end.equals(start) ? String.valueOf(start) : start + "-" + end;
    }

    /** 답변에 새어 나온 조각 번호를 지운다 */
    public static String stripPassageNumbers(String text) {
        if (text == null) {
            return null;
        }
        return PASSAGE_NUMBER.matcher(text).replaceAll("").strip();
    }

    /**
     * 답변 끝의 출처 줄만 지운다. 본문 중간의 줄은 내용일 수 있어 두고, 끝에서부터 출처 줄·빈 줄을 걷어낸다.
     * 출처 줄뿐인 답이면 빈 답이 되지 않게 원래 글을 돌려준다.
     */
    public static String stripTrailingSourceLines(String text) {
        if (text == null) {
            return null;
        }
        String[] lines = text.strip().split("\n", -1);
        int end = lines.length;
        while (end > 0 && (lines[end - 1].isBlank() || SOURCE_LINE.matcher(lines[end - 1]).matches())) {
            end--;
        }
        if (end == 0) {
            return text.strip();
        }
        return String.join("\n", Arrays.copyOf(lines, end)).strip();
    }
}
