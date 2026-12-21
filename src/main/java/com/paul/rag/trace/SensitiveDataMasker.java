package com.paul.rag.trace;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 寫入日誌前遮罩個資。使用者可能在問題裡貼上自己的電話、Email、身分證字號或卡號，
 * 日誌會被集中收集、保存很久、給很多人看，不能留下原文。只遮罩日誌，不改動回給使用者的內容。
 *
 * <p>順序有意義：卡號（13–19 位數字）先處理，避免其中一段被當成電話。
 */
public final class SensitiveDataMasker {

    private record Rule(Pattern pattern, String replacement) {}

    private static final List<Rule> RULES = List.of(
            new Rule(Pattern.compile("(?<!\\d)(?:\\d[ -]?){12,18}\\d(?!\\d)"), "[卡號]"),
            new Rule(Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+"), "[EMAIL]"),
            new Rule(Pattern.compile("(?<![A-Za-z0-9])[A-Z][12489]\\d{8}(?!\\d)"), "[身分證]"),
            new Rule(Pattern.compile("(?<!\\d)09\\d{2}[ -]?\\d{3}[ -]?\\d{3}(?!\\d)"), "[手機]"));

    private SensitiveDataMasker() {
    }

    public static String mask(String text) {
        if (text == null) {
            return null;
        }
        String masked = text;
        for (Rule rule : RULES) {
            masked = rule.pattern().matcher(masked).replaceAll(rule.replacement());
        }
        return masked;
    }
}
