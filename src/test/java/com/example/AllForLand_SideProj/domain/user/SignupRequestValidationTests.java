package com.example.AllForLand_SideProj.domain.user;

import com.example.AllForLand_SideProj.domain.user.dto.SignupRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [QA 1차] 경계값 분석 — 회원가입 입력(SignupRequest). 서버·DB 없이 Bean Validation만 돌린다.
 * 기본 데이터: loginId "tester_01", password "password1", passwordConfirm "password1", nickname "테스터".
 * 각 케이스는 이 값에서 한 필드만 바꾼다. docs/testing/qa-report-1209.md
 */
class SignupRequestValidationTests {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private static SignupRequest base() {
        return new SignupRequest("tester_01", "password1", "password1", "테스터");
    }

    private Set<String> invalidFields(SignupRequest request) {
        return validator.validate(request).stream()
                .map(v -> v.getPropertyPath().toString())
                .collect(Collectors.toSet());
    }

    private Set<String> messages(SignupRequest request) {
        return validator.validate(request).stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());
    }

    private static SignupRequest withLoginId(String v) { return new SignupRequest(v, "password1", "password1", "테스터"); }
    private static SignupRequest withPassword(String v) { return new SignupRequest("tester_01", v, v, "테스터"); }
    private static SignupRequest withNickname(String v) { return new SignupRequest("tester_01", "password1", "password1", v); }

    @Test
    void baseRequestIsValid() {
        assertTrue(invalidFields(base()).isEmpty());
    }

    // ---- 아이디: 4~50자, 영문·숫자·밑줄 ----------------------------------------------

    @Test
    void loginIdLengthBoundary_3_4_50_51() {
        assertEquals(Set.of("loginId"), invalidFields(withLoginId("a".repeat(3))), "\"a\" × 3 → 거부 (최솟값-1)");
        assertTrue(invalidFields(withLoginId("a".repeat(4))).isEmpty(), "\"a\" × 4 → 통과 (최솟값)");
        assertTrue(invalidFields(withLoginId("a".repeat(50))).isEmpty(), "\"a\" × 50 → 통과 (최댓값)");
        assertEquals(Set.of("loginId"), invalidFields(withLoginId("a".repeat(51))), "\"a\" × 51 → 거부 (최댓값+1)");
        assertTrue(messages(withLoginId("a".repeat(51))).contains("아이디는 4~50자로 입력해 주세요."));
    }

    @ParameterizedTest(name = "아이디 통과: [{0}]")
    @ValueSource(strings = {"abcd", "ABCD", "user_01", "____", "0000", "a1_B2"})
    void loginIdAllowedCharacters(String loginId) {
        assertTrue(invalidFields(withLoginId(loginId)).isEmpty());
    }

    @ParameterizedTest(name = "아이디 거부: [{0}]")
    @ValueSource(strings = {
            "", "    ", "\t\n\t\n",          // 빈 값, 공백 4개, 탭·줄바꿈
            "user 01", " user", "user ",     // 가운데·앞·뒤 공백
            "user-01", "user.01", "user@01", // 허용하지 않는 기호
            "홍길동입니다", "ユーザー名",       // 한글, 일본어
            "user​01",                  // 폭 없는 공백이 낀 아이디
            "​​​​",      // 폭 없는 공백만 4개
            "ｕｓｅｒ",                        // 전각 영문자
            "user😀",                        // 이모지
            "<script>", "' OR '1'='1", "admin'--", "a;b;c"  // 주입 시도
    })
    void loginIdRejectedCharacters(String loginId) {
        assertEquals(Set.of("loginId"), invalidFields(withLoginId(loginId)));
    }

    @Test
    void loginIdNullIsRejected() {
        assertEquals(Set.of("loginId"), invalidFields(withLoginId(null)));
        assertTrue(messages(withLoginId(null)).contains("아이디를 입력해 주세요."));
    }

    // ---- 비밀번호: 8~72자 --------------------------------------------------------

    @Test
    void passwordLengthBoundary_7_8_72_73() {
        assertEquals(Set.of("password"), invalidFields(withPassword("p".repeat(7))), "\"p\" × 7 → 거부");
        assertTrue(invalidFields(withPassword("p".repeat(8))).isEmpty(), "\"p\" × 8 → 통과");
        assertTrue(invalidFields(withPassword("p".repeat(72))).isEmpty(), "\"p\" × 72 → 통과");
        assertEquals(Set.of("password"), invalidFields(withPassword("p".repeat(73))), "\"p\" × 73 → 거부");
    }

    @Test
    void passwordBlankValuesAreRejected() {
        for (String blank : new String[]{null, "", "        ", "\t\t\t\t\t\t\t\t"}) {
            assertTrue(invalidFields(new SignupRequest("tester_01", blank, "password1", "테스터")).contains("password"),
                    "비밀번호 [" + blank + "]");
        }
    }

    @Test
    void passwordAcceptsAnyVisibleCharacters() {
        for (String ok : new String[]{"pass word", "비밀번호비밀번호", "😀😀😀😀", "' OR 1=1 --", "<b>12345"}) {
            assertTrue(invalidFields(withPassword(ok)).isEmpty(), "비밀번호 [" + ok + "]");
        }
    }

    @Test
    void passwordConfirmBlankIsRejected() {
        for (String blank : new String[]{null, "", "   "}) {
            assertEquals(Set.of("passwordConfirm"),
                    invalidFields(new SignupRequest("tester_01", "password1", blank, "테스터")));
        }
    }

    /** 결함 U-4(수정됨 12-09): 73자 이상을 넣으면 최대 길이(72)를 알려 준다. 예전 문구는 "8자 이상 입력해 주세요"였다. */
    @Test
    void u4_tooLongPasswordMessageMentionsMaximum() {
        assertTrue(messages(withPassword("p".repeat(73))).stream().anyMatch(m -> m.contains("72")));
        assertEquals(Set.of("비밀번호는 8~72자로 입력해 주세요."), messages(withPassword("p".repeat(73))), "문구는 하나만");
        assertEquals(Set.of("비밀번호는 8~72자로 입력해 주세요."), messages(withPassword("p".repeat(7))), "짧을 때도 같은 문구");
    }

    /**
     * 결함 U-2(수정됨 12-09): BCrypt는 UTF-8 72바이트까지만 받는다. 글자 수는 72자 이하여도 바이트가 넘으면 검증에서 막고,
     * 비밀번호 칸에 한국어로 안내한다. "가" = 3바이트, "😀" = 4바이트(UTF-16으로는 2칸), "é" = 2바이트.
     */
    @Test
    void u2_passwordIsLimitedTo72Utf8Bytes() {
        String message = "비밀번호가 너무 깁니다. 영문·숫자는 72자, 한글은 24자까지 쓸 수 있어요.";
        assertTrue(invalidFields(withPassword("가".repeat(24))).isEmpty(), "\"가\" × 24 = 72바이트 → 통과");
        assertEquals(Set.of("password"), invalidFields(withPassword("가".repeat(25))), "\"가\" × 25 = 75바이트 → 거부");
        assertEquals(Set.of(message), messages(withPassword("가".repeat(25))));
        assertTrue(invalidFields(withPassword("😀".repeat(18))).isEmpty(), "\"😀\" × 18 = 72바이트 → 통과");
        assertEquals(Set.of(message), messages(withPassword("😀".repeat(19))), "\"😀\" × 19 = 76바이트 → 거부");
        assertTrue(invalidFields(withPassword("é".repeat(36))).isEmpty(), "\"é\" × 36 = 72바이트 → 통과");
        assertEquals(Set.of(message), messages(withPassword("é".repeat(37))), "\"é\" × 37 = 74바이트 → 거부");
        assertTrue(invalidFields(withPassword("p".repeat(69) + "가")).isEmpty(), "69 + 3 = 72바이트 → 통과");
        assertEquals(Set.of(message), messages(withPassword("p".repeat(70) + "가")), "70 + 3 = 73바이트(71자) → 거부");
    }

    // ---- 닉네임: 1~50자 ---------------------------------------------------------

    @Test
    void nicknameLengthBoundary_1_50_51() {
        assertTrue(invalidFields(withNickname("가")).isEmpty(), "\"가\" × 1 → 통과");
        assertTrue(invalidFields(withNickname("가".repeat(50))).isEmpty(), "\"가\" × 50 → 통과");
        assertEquals(Set.of("nickname"), invalidFields(withNickname("가".repeat(51))), "\"가\" × 51 → 거부");
    }

    @Test
    void nicknameBlankValuesAreRejected() {
        // 빈 값, 공백, 탭·줄바꿈, 전각 공백(U+3000), em space(U+2003)
        for (String blank : new String[]{null, "", "   ", "\t\n", "　", "  "}) {
            assertEquals(Set.of("nickname"), invalidFields(withNickname(blank)), "닉네임 [" + blank + "]");
        }
    }

    @Test
    void nicknameAcceptsVisibleText() {
        for (String ok : new String[]{"테스터", "Tester", "7", "😀", "<img src=x onerror=alert(1)>", "​닉"}) {
            assertTrue(invalidFields(withNickname(ok)).isEmpty(), "닉네임 [" + ok + "]");
        }
    }

    /**
     * 결함 U-1(수정됨 12-09): 보이지 않는 글자만 있는 닉네임은 거부한다. 맛집의 R-1과 같은 종류다. 고치기 전에는 통과했다.
     * @NotBlank는 유니코드 공백(전각 공백 등)은 거르지만, 공백으로 분류되지 않는 보이지 않는 글자는 거르지 못한다.
     * 폭 없는 공백(U+200B) 등은 strip()으로도 지워지지 않아 그대로 저장되고, 화면 상단에는 "님"만 보인다.
     */
    @ParameterizedTest(name = "U-1 보이지 않는 닉네임 [{index}]")
    @ValueSource(strings = {"​", "​​", " ", "﻿", "⁠", "‍", "­", "ㅤ", "​ 　\t"})
    void u1_invisibleOnlyNicknameIsRejected(String nickname) {
        assertEquals(Set.of("nickname"), invalidFields(withNickname(nickname)));
        assertTrue(messages(withNickname(nickname)).contains("닉네임을 입력해 주세요."));
    }

    /** U-1 수정 뒤에도 보이는 글자가 하나라도 있으면 통과한다(보이지 않는 글자가 섞여 있어도). */
    @Test
    void u1_nicknameWithAtLeastOneVisibleCharacterPasses() {
        for (String ok : new String[]{"\u200B닉", "닉\u3164", "\u00A0A\u00A0", "❤\uFE0F", "ㄱ", "·", "가".repeat(49) + "\u200B"}) {
            assertTrue(invalidFields(withNickname(ok)).isEmpty(), "닉네임 [" + ok + "]");
        }
    }

}
