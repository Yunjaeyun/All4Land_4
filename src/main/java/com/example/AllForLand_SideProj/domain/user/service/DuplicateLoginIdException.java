package com.example.AllForLand_SideProj.domain.user.service;

/** 이미 있는 아이디로 가입하려 할 때. 다른 IllegalArgumentException(예: BCrypt 길이 오류)과 섞이지 않게 따로 둔다 (결함 U-2). */
public class DuplicateLoginIdException extends RuntimeException {
    public static final String MESSAGE = "이미 사용 중인 아이디입니다.";

    public DuplicateLoginIdException() {
        super(MESSAGE);
    }
}
