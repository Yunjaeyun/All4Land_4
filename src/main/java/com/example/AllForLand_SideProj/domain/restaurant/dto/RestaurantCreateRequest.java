package com.example.AllForLand_SideProj.domain.restaurant.dto;

import com.example.AllForLand_SideProj.global.validation.VisibleText;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;

public record RestaurantCreateRequest(
        // 이름·주소에는 보이는 글자가 하나 이상 있어야 한다 (U+200B 폭 없는 공백, U+00A0 등 \p{Z}·\p{C}만 있는 값 거부 — 결함 R-1)
        @NotBlank(message = "상호명을 입력해 주세요.")
        @Size(max = 150, message = "상호명은 150자 이하로 입력해 주세요.")
        @Pattern(regexp = VISIBLE_TEXT, message = "상호명을 입력해 주세요.")
        String name,

        @NotBlank(message = "주소를 입력해 주세요.")
        @Size(max = 255, message = "주소는 255자 이하로 입력해 주세요.")
        @Pattern(regexp = VISIBLE_TEXT, message = "주소를 입력해 주세요.")
        String address,

        @NotNull(message = "위도가 필요합니다.")
        @DecimalMin(value = "-90", message = LATITUDE_RANGE)
        @DecimalMax(value = "90", message = LATITUDE_RANGE)
        @Digits(integer = 3, fraction = COORDINATE_FRACTION, message = "위도 형식이 올바르지 않습니다.")
        BigDecimal latitude,

        @NotNull(message = "경도가 필요합니다.")
        @DecimalMin(value = "-180", message = LONGITUDE_RANGE)
        @DecimalMax(value = "180", message = LONGITUDE_RANGE)
        @Digits(integer = 3, fraction = COORDINATE_FRACTION, message = "경도 형식이 올바르지 않습니다.")
        BigDecimal longitude,

        @Size(max = 50, message = "음식 종류는 50자 이하로 입력해 주세요.")
        String cuisineType,

        @DecimalMin(value = "0.0", message = "평점은 0~5 사이로 입력해 주세요.")
        @DecimalMax(value = "5.0", message = "평점은 0~5 사이로 입력해 주세요.")
        @Digits(integer = 1, fraction = 2, message = "평점은 소수 둘째 자리까지 입력해 주세요.")
        BigDecimal rating
) {
    /** 보이는 글자가 하나 이상. 닉네임·레이어 이름과 같은 규칙을 쓴다 ({@link VisibleText}). */
    static final String VISIBLE_TEXT = VisibleText.PATTERN;

    /** 범위 밖 좌표의 안내 문구 (결함 N-5: 기본값이 영어 "must be less than or equal to 90"이었다). */
    static final String LATITUDE_RANGE = "위도는 -90~90 사이로 입력해 주세요.";
    static final String LONGITUDE_RANGE = "경도는 -180~180 사이로 입력해 주세요.";

    /**
     * 위도·경도 소수 자릿수 상한 (결함 R-2: 1E-999999999 같은 값이 setScale에서 500·CPU 소모를 일으켰다).
     * 화면은 지도 클릭 좌표(JS double, 그리니치 근처 경도는 소수 20자리 넘게 나올 수 있음)를 그대로 보내고
     * 서비스가 8자리로 반올림하므로 8이 아니라 넉넉하게 30으로 둔다. 30자리 반올림 비용은 무시할 수준이다.
     */
    static final int COORDINATE_FRACTION = 30;
}
