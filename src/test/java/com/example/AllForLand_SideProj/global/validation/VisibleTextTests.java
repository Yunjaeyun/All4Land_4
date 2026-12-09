package com.example.AllForLand_SideProj.global.validation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** [QA 1차 수정] 결함 U-1·L-1(·R-1)이 함께 쓰는 "보이는 글자 1개 이상" 규칙. docs/testing/defect-fix-log.md */
class VisibleTextTests {

    @Test
    void invisibleOnlyTextHasNoVisibleCharacter() {
        String[] invisible = {
                null, "", " ", "\t\n", " ", " ", "　",          // 공백·구분자
                "​", "‌", "‍", "⁠", "﻿", "­",   // 서식 문자
                "ㅤ", "ᅟ", "ᅠ", "ﾠ",                       // 한글 채움 문자 (분류는 글자)
                "⠀", "͏", "️", "᠎",                       // 빈 점자, 결합 문자, 변형 선택자
                "​ ㅤ\t ﻿"};
        for (String text : invisible) {
            assertFalse(VisibleText.hasVisibleCharacter(text), "U+" + (text == null || text.isEmpty() ? "-" : Integer.toHexString(text.codePointAt(0))));
            if (text != null) assertFalse(text.matches(VisibleText.PATTERN));
        }
    }

    @Test
    void textWithOneVisibleCharacterPasses() {
        for (String text : new String[]{"가", "a", "7", "·", "😀", "❤️", "ㄱ", "​가", "ㅤaㅤ", "é", "　가　", "\n가\n"}) {
            assertTrue(VisibleText.hasVisibleCharacter(text), text);
            assertTrue(text.matches(VisibleText.PATTERN), text);
        }
    }

    @Test
    void longInvisibleTextIsCheckedQuickly() {
        String text = "​".repeat(1_000_000);
        long start = System.nanoTime();
        assertFalse(VisibleText.hasVisibleCharacter(text));
        assertFalse(text.matches(VisibleText.PATTERN));
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000);
    }
}
