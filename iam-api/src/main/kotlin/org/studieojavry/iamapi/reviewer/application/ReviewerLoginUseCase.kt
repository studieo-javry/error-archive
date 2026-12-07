package org.studieojavry.iamapi.reviewer.application

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.studieojavry.iamapi.auth.application.port.JwtIssuerPort
import org.studieojavry.iamapi.auth.application.port.UserRepositoryPort
import org.studieojavry.iamapi.reviewer.config.ReviewerProperties
import java.time.Instant

/**
 * 채용 담당자 "내 계정 둘러보기" — OAuth 없이 **소유자 계정**(targetUserId)에 대한
 * 읽기 전용(`roles=["VIEWER"]`) access 토큰을 발급한다.
 *
 * - 토큰 subject = 소유자 userId → 리뷰어는 소유자의 실제 데이터를 그대로 본다.
 * - 쓰기는 각 서비스의 `ViewerReadOnlyFilter` 가 403 으로 막아 계정이 변형되지 않는다.
 * - refresh 없음, 짧은 TTL(만료 시 버튼 재클릭). public 진입이라 gateway per-IP rate-limit 로 남용 방어.
 */
@Service
class ReviewerLoginUseCase(
    private val userRepository: UserRepositoryPort,
    private val jwtIssuer: JwtIssuerPort,
    private val props: ReviewerProperties,
) {

    @Transactional(readOnly = true)
    fun invoke(): Result {
        check(props.enabled) { "reviewer access is disabled" }
        require(props.targetUserId > 0) {
            "reviewer.target-user-id must be set (>0) when reviewer access is enabled"
        }

        val owner = userRepository.findById(props.targetUserId)
            ?: throw IllegalStateException("reviewer target user not found: id=${props.targetUserId}")

        val expiresAt = Instant.now().plusSeconds(props.tokenTtlSeconds)
        val accessToken = jwtIssuer.issueViewerAccessToken(userId = owner.id!!, expiresAt = expiresAt)

        return Result(
            userId = owner.id,
            accessToken = accessToken,
            accessTokenExpiresAt = expiresAt,
            displayName = owner.displayName,
            defaultWorkspaceId = owner.defaultWorkspaceId,
        )
    }

    data class Result(
        val userId: Long,
        val accessToken: String,
        val accessTokenExpiresAt: Instant,
        val displayName: String,
        val defaultWorkspaceId: Long?,
    )
}
