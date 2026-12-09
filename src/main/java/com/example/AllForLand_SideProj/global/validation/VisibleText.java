package com.example.AllForLand_SideProj.global.validation;

import java.util.regex.Pattern;

/**
 * "보이는 글자가 하나 이상 있다"는 검사 (결함 R-1, U-1, L-1).
 * 보이지 않는 글자 = 공백(\s) · 구분자(\p{Z}: NBSP, 전각 공백 등) · 제어·서식 문자(\p{C}: U+200B, U+FEFF, U+2060, U+00AD 등)
 * + 분류는 글자·기호·결합 문자지만 화면에 아무것도 그리지 않는 채움 문자
 * (U+3164·U+115F·U+1160·U+FFA0 한글 채움, U+2800 빈 점자, U+034F, U+17B4·U+17B5, U+180B~U+180F, U+FE00~U+FE0F 변형 선택자).
 */
public final class VisibleText {
    private static final String VISIBLE_CHARACTER =
            "[^\\s\\p{Z}\\p{C}\\u034F\\u115F\\u1160\\u17B4\\u17B5\\u180B-\\u180F\\u2800\\u3164\\uFE00-\\uFE0F\\uFFA0]";

    /** Bean Validation {@code @Pattern}용: 값 전체가 맞아야 하므로 앞뒤에 {@code .*}를 붙였다. 길이에 선형이다. */
    public static final String PATTERN = "(?s).*" + VISIBLE_CHARACTER + ".*";

    private static final Pattern VISIBLE = Pattern.compile(VISIBLE_CHARACTER);

    private VisibleText() {}

    public static boolean hasVisibleCharacter(String text) {
        return text != null && VISIBLE.matcher(text).find();
    }
}
