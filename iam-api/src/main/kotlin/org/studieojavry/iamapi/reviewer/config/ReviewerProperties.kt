package org.studieojavry.iamapi.reviewer.config

import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * 채용 담당자 "내 계정 둘러보기"(리뷰어 읽기 전용 세션) 설정.
 *
 * - [enabled] = false 면 리뷰어 토큰 발급 비활성(기본). prod/stg overlay 의 `REVIEWER_ENABLED=true` 로 켠다.
 * - [targetUserId] = 리뷰어가 읽기 전용으로 둘러볼 **소유자 계정 id**. git 밖(overlay env/secret)에서 주입.
 *   기본 0 은 "미설정" 센티넬 — enabled 인데 0 이면 UseCase 가 fail-fast 한다
 *   (@ConfigurationProperties 기본값이 미해소 placeholder 를 가리는 것을 런타임 체크로 보완).
 * - 발급 토큰은 `roles=["VIEWER"]`, refresh 없이 [tokenTtlSeconds] 동안만 유효(만료 시 재버튼).
 *   쓰기(POST/PUT/PATCH/DELETE)는 `ViewerReadOnlyFilter` 가 403 으로 막는다.
 */
@Validated
@ConfigurationProperties(prefix = "reviewer")
data class ReviewerProperties(
    val enabled: Boolean = false,

    /** 리뷰어가 둘러볼 소유자 계정 id. enabled 면 > 0 이어야 함(UseCase 에서 강제). */
    val targetUserId: Long = 0,

    /** 리뷰어 토큰 TTL(초). refresh 없음 — 만료 시 버튼 재클릭. 기본 2시간. */
    @field:Min(300)
    val tokenTtlSeconds: Long = 7200,
)
