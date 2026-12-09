package com.example.AllForLand_SideProj.domain.user.dto;

import com.example.AllForLand_SideProj.global.validation.MaxUtf8Bytes;
import com.example.AllForLand_SideProj.global.validation.VisibleText;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SignupRequest(
        @NotBlank(message = "아이디를 입력해 주세요.")
        @Size(min = 4, max = 50, message = "아이디는 4~50자로 입력해 주세요.")
        @Pattern(regexp = "^[a-zA-Z0-9_]+$", message = "아이디는 영문, 숫자, 밑줄(_)만 사용할 수 있어요.")
        String loginId,

        @NotBlank(message = "비밀번호를 입력해 주세요.")
        @Size(min = 8, max = 72, message = "비밀번호는 8~72자로 입력해 주세요.")
        // BCrypt는 UTF-8 72바이트까지만 받는다. 한글은 한 글자가 3바이트라 24자까지다 (결함 U-2)
        @MaxUtf8Bytes(value = 72, message = "비밀번호가 너무 깁니다. 영문·숫자는 72자, 한글은 24자까지 쓸 수 있어요.")
        String password,

        @NotBlank(message = "비밀번호 확인을 입력해 주세요.")
        String passwordConfirm,

        @NotBlank(message = "닉네임을 입력해 주세요.")
        @Size(max = 50, message = "닉네임은 50자 이하로 입력해 주세요.")
        // 보이지 않는 글자(U+200B, U+00A0, U+3164 등)만 있는 닉네임 거부 (결함 U-1)
        @Pattern(regexp = VisibleText.PATTERN, message = "닉네임을 입력해 주세요.")
        String nickname
) {
}