package com.example.AllForLand_SideProj.domain.restaurant.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [테스트 보고서] 단위 테스트(화이트박스, 경계값 분석) — 맛집 등록 요청 검증 규칙.
 * Bean Validation을 직접 돌려 각 필드의 경계(최댓값, 최댓값+1, 최솟값-1, null, 공백)를 확인한다.
 * docs/testing/test-report.md
 */
class RestaurantCreateRequestValidationTests {

    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();

    @AfterAll
    static void close() {
        FACTORY.close();
    }

    private static RestaurantCreateRequest valid() {
        return new RestaurantCreateRequest("Dishoom", "7 Boundary St", new BigDecimal("51.52"), new BigDecimal("-0.07"),
                "Indian", new BigDecimal("4.5"));
    }

    private static Set<String> invalidFields(RestaurantCreateRequest request) {
        Set<ConstraintViolation<RestaurantCreateRequest>> violations = VALIDATOR.validate(request);
        return violations.stream().map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet());
    }

    private static RestaurantCreateRequest with(String field, Object value) {
        var r = valid();
        return switch (field) {
            case "name" -> new RestaurantCreateRequest((String) value, r.address(), r.latitude(), r.longitude(), r.cuisineType(), r.rating());
            case "address" -> new RestaurantCreateRequest(r.name(), (String) value, r.latitude(), r.longitude(), r.cuisineType(), r.rating());
            case "latitude" -> new RestaurantCreateRequest(r.name(), r.address(), (BigDecimal) value, r.longitude(), r.cuisineType(), r.rating());
            case "longitude" -> new RestaurantCreateRequest(r.name(), r.address(), r.latitude(), (BigDecimal) value, r.cuisineType(), r.rating());
            case "cuisineType" -> new RestaurantCreateRequest(r.name(), r.address(), r.latitude(), r.longitude(), (String) value, r.rating());
            case "rating" -> new RestaurantCreateRequest(r.name(), r.address(), r.latitude(), r.longitude(), r.cuisineType(), (BigDecimal) value);
            default -> throw new IllegalArgumentException(field);
        };
    }

    @Test
    void validRequestHasNoViolations() {
        assertEquals(Set.of(), invalidFields(valid()));
        // 선택 항목은 비워도 된다
        assertEquals(Set.of(), invalidFields(with("cuisineType", null)));
        assertEquals(Set.of(), invalidFields(with("rating", null)));
    }

    @ParameterizedTest(name = "{0} 길이 {1} → 유효 {2}")
    @CsvSource({
            "name, 150, true", "name, 151, false",
            "address, 255, true", "address, 256, false",
            "cuisineType, 50, true", "cuisineType, 51, false",
    })
    void textLengthBoundaries(String field, int length, boolean valid) {
        assertEquals(valid, invalidFields(with(field, "가".repeat(length))).isEmpty());
    }

    @ParameterizedTest(name = "{0} = {1} → 유효 {2}")
    @CsvSource({
            "latitude, 90, true", "latitude, -90, true", "latitude, 90.00000001, false", "latitude, -90.00000001, false",
            "longitude, 180, true", "longitude, -180, true", "longitude, 180.00000001, false", "longitude, -180.1, false",
            "rating, 0, true", "rating, 5, true", "rating, 5.0, true", "rating, -0.01, false", "rating, 5.01, false",
    })
    void numericRangeBoundaries(String field, String value, boolean valid) {
        assertEquals(valid, invalidFields(with(field, new BigDecimal(value))).isEmpty());
    }

    /** 결함 N-5 회귀(수정됨): 범위 밖 위도·경도는 한국어 문구 하나만 낸다(전에는 영어 기본 문구 "must be less than or equal to 90"). */
    @ParameterizedTest(name = "{0} = {1} → {2}")
    @CsvSource({
            "latitude, 90.00000001, 위도는 -90~90 사이로 입력해 주세요.",
            "latitude, -90.00000001, 위도는 -90~90 사이로 입력해 주세요.",
            "latitude, 91, 위도는 -90~90 사이로 입력해 주세요.",
            "latitude, -999, 위도는 -90~90 사이로 입력해 주세요.",
            "longitude, 180.00000001, 경도는 -180~180 사이로 입력해 주세요.",
            "longitude, -180.00000001, 경도는 -180~180 사이로 입력해 주세요.",
            "longitude, 181, 경도는 -180~180 사이로 입력해 주세요.",
            "longitude, -999, 경도는 -180~180 사이로 입력해 주세요.",
    })
    void n5_outOfRangeCoordinatesHaveKoreanMessages(String field, String value, String message) {
        var violations = VALIDATOR.validate(with(field, new BigDecimal(value)));
        assertEquals(java.util.List.of(message), violations.stream().map(ConstraintViolation::getMessage).toList());
        assertEquals(Set.of(field), invalidFields(with(field, new BigDecimal(value))));
    }

    /** N-5: 경계 안쪽 값(±90, ±180, 바로 안쪽)에는 범위 문구가 나오지 않는다. */
    @ParameterizedTest(name = "{0} = {1} 통과")
    @CsvSource({
            "latitude, 90", "latitude, -90", "latitude, 89.99999999", "latitude, -89.99999999", "latitude, 90.000",
            "longitude, 180", "longitude, -180", "longitude, 179.99999999", "longitude, -179.99999999",
    })
    void n5_coordinatesOnTheBoundaryPass(String field, String value) {
        assertEquals(Set.of(), invalidFields(with(field, new BigDecimal(value))));
    }

    @Test
    void requiredFieldsRejectNullEmptyAndAsciiBlank() {
        for (String blank : new String[]{null, "", "   ", "\t\n"}) {
            assertTrue(invalidFields(with("name", blank)).contains("name"), "name=" + blank);
            assertTrue(invalidFields(with("address", blank)).contains("address"), "address=" + blank);
        }
        assertTrue(invalidFields(with("latitude", null)).contains("latitude"));
        assertTrue(invalidFields(with("longitude", null)).contains("longitude"));
    }

    @Test
    void scriptTagsAreAcceptedAsPlainTextByTheServer() {
        // 서버는 HTML을 거르지 않고 글자 그대로 저장한다. 안전은 화면(restaurant.js)이 textContent로만 그리는 데 달려 있다
        // (src/test/js/restaurant-xss.test.cjs에서 확인).
        assertEquals(Set.of(), invalidFields(with("name", "<img src=x onerror=alert(1)>")));
    }

    /** 전각 공백·em space만 있는 이름은 @NotBlank가 막는다(Character.isWhitespace 기준). */
    @Test
    void unicodeWhitespaceOnlyNameIsRejected() {
        assertTrue(invalidFields(with("name", "\u3000")).contains("name"));
        assertTrue(invalidFields(with("address", "\u2003\u2003")).contains("address"));
    }

    /** 결함 R-1 회귀(수정됨): 보이지 않는 글자(U+200B, U+00A0, U+FEFF, U+2060)만 있는 이름·주소는 거부한다. */
    @Test
    void r1_invisibleCharacterOnlyNameAndAddressAreRejected() {
        for (String invisible : new String[]{"\u200B", "\u200B\u200B", "\u00A0\u00A0", "\uFEFF", "\u2060", "\u200B \u00A0\t"}) {
            assertTrue(invalidFields(with("name", invisible)).contains("name"), "name=" + invisible.codePoints().boxed().toList());
            assertTrue(invalidFields(with("address", invisible)).contains("address"), "address=" + invisible.codePoints().boxed().toList());
        }
    }

    @Test
    void expected_invisibleCharacterOnlyNameIsRejected() {
        assertTrue(invalidFields(with("name", "\u200B")).contains("name"));
        assertTrue(invalidFields(with("address", "\u00A0\u00A0")).contains("address"));
    }

    /** R-1 경계: 보이는 글자가 하나라도 있으면 통과한다 — 한글·영어·숫자·이모지·기호, 보이지 않는 글자가 섞인 이름. */
    @Test
    void r1_namesWithAtLeastOneVisibleCharacterPass() {
        for (String name : new String[]{"김밥천국", "Dishoom", "7", "😀", "🍜 라멘", "Café Nero", "\u200B김밥\u00A0", "·"}) {
            assertEquals(Set.of(), invalidFields(with("name", name)), "name=" + name);
        }
    }

    /** 결함 R-2 회귀(수정됨): 지수 표기의 아주 작은 값은 소수 자릿수(@Digits) 검사에서 거부된다 → 서비스 setScale까지 가지 않는다. */
    @Test
    void r2_hugeExponentValuesAreRejectedByDigits() {
        assertTrue(invalidFields(with("latitude", new BigDecimal("1E-999999999"))).contains("latitude"));
        assertTrue(invalidFields(with("longitude", new BigDecimal("-1E-600000000"))).contains("longitude"));
        assertTrue(invalidFields(with("rating", new BigDecimal("1E-999999999"))).contains("rating"));
    }

    @Test
    void expected_hugeExponentValuesAreRejected() {
        assertFalse(invalidFields(with("latitude", new BigDecimal("1E-600000000"))).isEmpty());
        assertFalse(invalidFields(with("rating", new BigDecimal("1E-600000000"))).isEmpty());
    }

    /**
     * R-2 경계: 정상 좌표는 계속 통과한다. 화면은 지도 클릭 좌표(JS double)를 반올림 없이 보내므로
     * 소수 8자리보다 긴 값(그리니치 근처 경도는 20자리 이상)도 통과해야 한다. 상한은 30자리.
     */
    @ParameterizedTest(name = "{0} = {1} → 유효 {2}")
    @CsvSource({
            "latitude, 51.12345678, true", "longitude, -0.12345678, true",
            "latitude, 51.50735091234567, true", "longitude, -0.12775829999999999, true",
            "longitude, -0.0000012345678901234567, true", "longitude, 1.2345678901234567E-7, true",
            "latitude, 51.123456789012345678901234567890, true", "latitude, 51.1234567890123456789012345678901, false",
            "longitude, 1E-30, true", "longitude, 1E-31, false",
            "rating, 4.5, true", "rating, 4.55, true", "rating, 4.50, true", "rating, 4.555, false",
    })
    void r2_digitsBoundaries(String field, String value, boolean valid) {
        assertEquals(valid, invalidFields(with(field, new BigDecimal(value))).isEmpty());
    }
}
