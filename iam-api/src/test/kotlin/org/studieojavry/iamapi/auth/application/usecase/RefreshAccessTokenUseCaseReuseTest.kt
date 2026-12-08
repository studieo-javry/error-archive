package org.studieojavry.iamapi.auth.application.usecase

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.studieojavry.iamapi.auth.application.command.RefreshAccessTokenCommand
import org.studieojavry.iamapi.auth.application.port.JwtIssuerPort
import org.studieojavry.iamapi.auth.application.port.RefreshTokenRepositoryPort
import org.studieojavry.iamapi.auth.application.port.SecureRandomPort
import org.studieojavry.iamapi.auth.application.port.UserRepositoryPort
import org.studieojavry.iamapi.auth.config.JwtProperties
import org.studieojavry.iamapi.auth.domain.model.RefreshToken
import org.studieojavry.iamapi.auth.domain.model.User
import org.studieojavry.iamapi.auth.domain.model.vo.Theme
import org.studieojavry.iamapi.auth.domain.model.vo.UserStatus
import org.studieojavry.iamapi.shared.util.HashUtils
import java.time.Instant
import java.util.UUID

/**
 * refresh 토큰 **재사용 감지(reuse detection) → family 폭파** 회귀 테스트.
 *
 * 왜 필요한가: [RefreshAccessTokenUseCase.invoke] 는 이미 revoke 된(=회전으로 폐기된) refresh 토큰이 다시
 * 제시되면 탈취로 간주해 `revokeFamily(familyId)` 로 그 디바이스 세션 **전체**를 무효화한다. 이 분기는 OAuth
 * refresh rotation 보안의 핵심이지만 자동 검증이 없어 리팩터 한 번에 조용히 깨질 수 있었다. 아래에서 양성(정상
 * 회전)·음성(재사용/미인식/만료) 경로를 모두 못박는다. 외부 의존(DB/JWT)은 in-memory fake 로 대체해 결정적·빠르게.
 */
class RefreshAccessTokenUseCaseReuseTest {

    // ── fakes ──────────────────────────────────────────────────────
    private class FakeRefreshTokenRepository : RefreshTokenRepositoryPort {
        val byHash = linkedMapOf<String, RefreshToken>()
        var revokeFamilyCalls = 0

        override fun save(token: RefreshToken): RefreshToken {
            byHash[token.tokenHash] = token
            return token
        }

        override fun findByTokenHash(tokenHash: String): RefreshToken? = byHash[tokenHash]

        override fun revokeFamily(familyId: UUID) {
            revokeFamilyCalls++
            byHash.values.filter { it.familyId == familyId }.forEach { it.revoke() }
        }

        override fun revokeAllByUserId(userId: Long) {
            byHash.values.filter { it.userId == userId }.forEach { it.revoke() }
        }

        override fun findActiveSessionsByUserId(userId: Long, now: Instant): List<RefreshToken> =
            byHash.values.filter { it.userId == userId && it.isUsable(now) }

        override fun revokeFamilyIfOwner(familyId: UUID, userId: Long): Int {
            val targets = byHash.values.filter { it.familyId == familyId && it.userId == userId && !it.isRevoked }
            targets.forEach { it.revoke() }
            return targets.size
        }
    }

    private class FakeUserRepository(private val user: User?) : UserRepositoryPort {
        override fun findById(id: Long): User? = user?.takeIf { it.id == id }
        override fun save(user: User): User = user
        override fun existsByHandle(handle: String): Boolean = false
        override fun findPendingDeletionBefore(threshold: Instant, limit: Int): List<User> = emptyList()
        override fun searchByDisplayNamePrefix(prefix: String, limit: Int): List<User> = emptyList()
        override fun findActiveByDisplayName(displayName: String): List<User> = emptyList()
        override fun findAllByIds(ids: Collection<Long>): List<User> = emptyList()
        override fun findByHandle(handle: String): User? = null
        override fun findGuests(limit: Int): List<User> = emptyList()
        override fun deleteById(id: Long) = Unit
        override fun deleteGuestsExcept(keepHandle: String): Int = 0
        override fun findSignupsSince(since: Instant, limit: Int): List<User> = emptyList()
    }

    private class FakeJwtIssuer : JwtIssuerPort {
        override fun issueAccessToken(userId: Long, expiresAt: Instant): String = "access-for-$userId"
        override fun issueGuestAccessToken(userId: Long, expiresAt: Instant): String = "guest-$userId"
        override fun issueSseTicket(userId: Long, expiresAt: Instant): String = "sse-$userId"
    }

    /** 매 호출마다 서로 다른 url-safe 토큰을 돌려주는 결정적 fake. */
    private class SequentialSecureRandom(private vararg val tokens: String) : SecureRandomPort {
        private var idx = 0
        override fun generateUrlSafeToken(byteLength: Int): String = tokens[idx++]
    }

    // ── fixtures ───────────────────────────────────────────────────
    private val userId = 1L
    private val familyId: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000aa")

    private fun activeUser(): User = User.rehydrate(
        id = userId, email = null, handle = "tester", displayName = "Tester", avatarUrl = null,
        bio = null, status = UserStatus.ACTIVE, pendingDeletionAt = null, language = null,
        timezone = null, theme = Theme.SYSTEM, defaultWorkspaceId = null, isGuest = false,
        createdAt = Instant.now(), updatedAt = Instant.now(),
    )

    private fun jwtProps() = JwtProperties(
        secret = "x".repeat(64), issuer = "iam", audience = "error-archive",
    )

    private fun useCase(
        repo: FakeRefreshTokenRepository,
        user: User? = activeUser(),
        secureRandom: SecureRandomPort = SequentialSecureRandom("rotated-1", "rotated-2"),
    ) = RefreshAccessTokenUseCase(repo, FakeUserRepository(user), FakeJwtIssuer(), secureRandom, jwtProps())

    /** family 안에 활성 refresh 토큰 1건을 심고, 그 **raw** 값을 반환. */
    private fun seedActiveToken(repo: FakeRefreshTokenRepository, raw: String, expiresAt: Instant = Instant.now().plusSeconds(3600)): String {
        repo.save(
            RefreshToken.issue(
                userId = userId, familyId = familyId, tokenHash = HashUtils.sha256(raw),
                rememberMe = false, expiresAt = expiresAt,
            ),
        )
        return raw
    }

    // ── tests ──────────────────────────────────────────────────────
    @Test
    fun `정상 회전 — 이전 토큰 revoke + replacedBy 세팅, 새 토큰 발급`() {
        val repo = FakeRefreshTokenRepository()
        val t1 = seedActiveToken(repo, "refresh-1")
        val uc = useCase(repo)

        val result = uc.invoke(RefreshAccessTokenCommand(refreshToken = t1))

        assertEquals("rotated-1", result.refreshToken, "SecureRandom 이 낸 새 raw 토큰이 반환돼야 함")
        val old = repo.findByTokenHash(HashUtils.sha256("refresh-1"))!!
        assertTrue(old.isRevoked, "회전된 이전 토큰은 revoke")
        assertEquals(HashUtils.sha256("rotated-1"), old.replacedByHash, "replacedByHash 가 새 토큰 해시로 연결")
        val fresh = repo.findByTokenHash(HashUtils.sha256("rotated-1"))
        assertNotNull(fresh, "새 토큰이 저장돼야 함")
        assertFalse(fresh!!.isRevoked, "새 토큰은 사용 가능")
        assertEquals(familyId, fresh.familyId, "회전은 같은 family 를 유지")
        assertEquals(0, repo.revokeFamilyCalls, "정상 회전에서는 family 폭파가 일어나지 않음")
    }

    @Test
    fun `재사용 감지 — revoke 된 토큰 재제시 시 family 전체 폭파 + 예외`() {
        val repo = FakeRefreshTokenRepository()
        val t1 = seedActiveToken(repo, "refresh-1")
        // 1차 회전: t1 -> rotated-1 (t1 revoke)
        useCase(repo).invoke(RefreshAccessTokenCommand(refreshToken = t1))

        // 공격자(또는 복제본)가 이미 회전된 t1 을 재제시
        val ex = assertThrows(RefreshAccessTokenUseCase.InvalidRefreshTokenException::class.java) {
            useCase(repo, secureRandom = SequentialSecureRandom("should-not-be-used")).invoke(
                RefreshAccessTokenCommand(refreshToken = t1),
            )
        }
        assertTrue(ex.message!!.contains("reuse"), "재사용 감지 메시지여야 함: ${ex.message}")
        assertEquals(1, repo.revokeFamilyCalls, "revokeFamily 가 정확히 1회 호출돼야 함")

        // 핵심: 재사용 감지로 **같은 family 의 현재 유효 토큰(rotated-1)까지 무효화**
        val rotated = repo.findByTokenHash(HashUtils.sha256("rotated-1"))!!
        assertTrue(rotated.isRevoked, "family 폭파로 현재 세션 토큰까지 revoke 되어야 함(탈취 차단)")
        assertTrue(repo.findActiveSessionsByUserId(userId).isEmpty(), "해당 사용자의 활성 세션이 남지 않아야 함")
    }

    @Test
    fun `미인식 토큰 — not recognized`() {
        val repo = FakeRefreshTokenRepository()
        val ex = assertThrows(RefreshAccessTokenUseCase.InvalidRefreshTokenException::class.java) {
            useCase(repo).invoke(RefreshAccessTokenCommand(refreshToken = "never-issued"))
        }
        assertTrue(ex.message!!.contains("not recognized"), ex.message)
        assertEquals(0, repo.revokeFamilyCalls, "미인식은 family 폭파 대상 아님")
    }

    @Test
    fun `만료 토큰 — expired (단, revoke 안 된 토큰이므로 family 폭파 아님)`() {
        val repo = FakeRefreshTokenRepository()
        val expired = seedActiveToken(repo, "refresh-old", expiresAt = Instant.now().minusSeconds(10))
        val ex = assertThrows(RefreshAccessTokenUseCase.InvalidRefreshTokenException::class.java) {
            useCase(repo).invoke(RefreshAccessTokenCommand(refreshToken = expired))
        }
        assertTrue(ex.message!!.contains("expired"), ex.message)
        assertEquals(0, repo.revokeFamilyCalls, "만료는 재사용과 구분 — family 폭파 아님")
    }
}
