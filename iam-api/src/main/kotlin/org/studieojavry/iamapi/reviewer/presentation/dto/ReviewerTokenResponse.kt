package org.studieojavry.iamapi.reviewer.presentation.dto

import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

@Schema(description = "리뷰어(내 계정 둘러보기) 읽기 전용 토큰 응답")
data class ReviewerTokenResponse(
    @field:Schema(description = "토큰 타입", example = "Bearer")
    val tokenType: String,
    @field:Schema(description = "읽기 전용 access 토큰(roles=[VIEWER], refresh 없음)")
    val accessToken: String,
    @field:Schema(description = "access 토큰 만료 시각(UTC)")
    val accessTokenExpiresAt: Instant,
    @field:Schema(description = "소유자 계정 userId", example = "12")
    val userId: Long,
    @field:Schema(description = "소유자 표시 이름")
    val displayName: String,
    @field:Schema(description = "진입할 기본 워크스페이스 id(없으면 null)", example = "3")
    val defaultWorkspaceId: Long?,
)
