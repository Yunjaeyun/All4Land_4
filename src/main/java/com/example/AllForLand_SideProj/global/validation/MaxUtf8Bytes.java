package com.example.AllForLand_SideProj.global.validation;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;

/**
 * UTF-8로 바꿨을 때의 바이트 수 상한 (결함 U-2). BCrypt는 72바이트까지만 받는데 글자 수(@Size)로는 한글·이모지를 막지 못한다.
 * 글자 수가 이미 상한을 넘은 값은 @Size가 안내하므로 여기서는 통과시킨다(같은 칸에 문구가 두 번 뜨지 않게).
 */
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = MaxUtf8Bytes.Validator.class)
public @interface MaxUtf8Bytes {
    int value();
    String message() default "입력값이 너무 깁니다.";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<MaxUtf8Bytes, CharSequence> {
        private int max;

        @Override
        public void initialize(MaxUtf8Bytes constraint) {
            max = constraint.value();
        }

        @Override
        public boolean isValid(CharSequence value, ConstraintValidatorContext context) {
            if (value == null || value.length() > max) return true;
            return value.toString().getBytes(StandardCharsets.UTF_8).length <= max;
        }
    }
}
