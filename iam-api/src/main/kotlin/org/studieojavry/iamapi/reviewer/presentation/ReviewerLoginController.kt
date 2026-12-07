package org.studieojavry.iamapi.reviewer.presentation

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import org.studieojavry.iamapi.reviewer.application.ReviewerLoginUseCase
import org.studieojavry.iamapi.reviewer.config.ReviewerProperties
import org.studieojavry.iamapi.reviewer.presentation.dto.ReviewerTokenResponse

/**
 * 채용 담당자 "내 계정 둘러보기" — GitHub OAuth 없이 소유자 계정을 **읽기 전용**으로 둘러보는
 * 임시 세션을 발급한다. **public**(인증 불필요). gateway 에서 per-IP rate-limit 로 남용을 막는다.
 */
@Tag(
    name = "auth-reviewer",
    description = "내 계정 둘러보기 — OAuth 우회 읽기 전용(VIEWER) 토큰 발급(public). 비활성 시 404.",
)
@SecurityRequirements
@RestController
@RequestMapping("/api/v1/auth")
class ReviewerLoginController(
    private val reviewerLoginUseCase: ReviewerLoginUseCase,
    private val props: ReviewerProperties,
) {

    @Operation(
        summary = "리뷰어 읽기 전용 토큰 발급 (OAuth 우회)",
        description = """
            회원가입/로그인 없이 **소유자 계정**을 읽기 전용으로 둘러볼 수 있는 임시 세션을 발급한다.
            응답의 access 토큰은 `roles=["VIEWER"]` 를 실어 **refresh 없이** 짧게 유효하다(만료 시 재발급).
            모든 변경 요청(POST/PUT/PATCH/DELETE)은 서버에서 403 으로 거부되어 계정 데이터는 변형되지 않는다.

            **인증**: 불필요. **비활성(reviewer.enabled=false)**: 404.
        """,
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "읽기 전용 토큰 + 진입 워크스페이스"),
        ApiResponse(responseCode = "404", description = "리뷰어 둘러보기 비활성", content = [Content()]),
    )
    @PostMapping("/reviewer")
    fun reviewer(): ReviewerTokenResponse {
        if (!props.enabled) throw ResponseStatusException(HttpStatus.NOT_FOUND, "reviewer access disabled")
        val r = reviewerLoginUseCase.invoke()
        return ReviewerTokenResponse(
            tokenType = "Bearer",
            accessToken = r.accessToken,
            accessTokenExpiresAt = r.accessTokenExpiresAt,
            userId = r.userId,
            displayName = r.displayName,
            defaultWorkspaceId = r.defaultWorkspaceId,
        )
    }
}
