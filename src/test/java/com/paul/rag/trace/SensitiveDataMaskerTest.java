package com.paul.rag.trace;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SensitiveDataMaskerTest {

    /** 為什麼重要：使用者常把個資貼進問題，日誌集中保存且多人可讀，原文不能留下。 */
    @Test
    void masksPersonalDataInQuestion() {
        String question = "我是 A123456789，電話 0912-345-678，信箱 amy.lin@example.com，卡號 4111 1111 1111 1111 要退款";

        assertThat(SensitiveDataMasker.mask(question))
                .isEqualTo("我是 [身分證]，電話 [手機]，信箱 [EMAIL]，卡號 [卡號] 要退款")
                .doesNotContain("A123456789", "0912", "amy.lin", "4111");
    }

    /** 為什麼重要：手機號碼常不加分隔符號，一樣要遮罩。 */
    @Test
    void masksPhoneWithoutSeparators() {
        assertThat(SensitiveDataMasker.mask("請回電0912345678")).isEqualTo("請回電[手機]");
    }

    /**
     * 為什麼重要：遮罩過頭會讓日誌失去溯源價值。問答裡常見的金額、天數、年份、
     * 版本號不是個資，必須原樣保留，否則看不出模型回答了什麼。
     */
    @Test
    void keepsOrdinaryNumbers() {
        String answer = "2026 年起退貨運費 150 元，需於 7 天內申請，超過 10000 元要主管簽核，版本 v2.1.1";

        assertThat(SensitiveDataMasker.mask(answer)).isEqualTo(answer);
    }
}
