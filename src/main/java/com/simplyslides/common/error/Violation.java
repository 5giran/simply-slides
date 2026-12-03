package com.simplyslides.common.error;

/** 에러 응답의 violations 한 줄: 어느 칸이(field) 왜(reason) 틀렸나. 예: {"field": "text", "reason": "REQUIRED"} */
public record Violation(String field, String reason) {
}
