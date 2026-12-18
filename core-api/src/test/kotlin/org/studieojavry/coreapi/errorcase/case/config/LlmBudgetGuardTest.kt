package org.studieojavry.coreapi.errorcase.case.config

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [LlmBudgetGuard.validate] 의 fail-safe 규칙 검증.
 *
 * 핵심: "안전한 기본값"은 열림이 아니라 닫힘 — LLM 이 켜진 운영 프로필에서 비용 밸브가 꺼져 있으면
 * 조용히 뜨는 대신 기동을 실패시킨다. local/test 만 무제한 허용.
 */
class LlmBudgetGuardTest {

    @Test
    fun `운영 프로필 + LLM on + globalPerDay 0 이면 기동 실패`() {
        val ex = assertThrows(IllegalStateException::class.java) {
            LlmBudgetGuard.validate(
                llmEnabled = true, rateLimitEnabled = true, globalPerDay = 0, activeProfiles = setOf("stg"),
            )
        }
        assertTrue(ex.message!!.contains("global-per-day"), ex.message)
    }

    @Test
    fun `운영 프로필 + LLM on + 리미터 자체 off 면 기동 실패`() {
        val ex = assertThrows(IllegalStateException::class.java) {
            LlmBudgetGuard.validate(
                llmEnabled = true, rateLimitEnabled = false, globalPerDay = 300, activeProfiles = setOf("prod"),
            )
        }
        assertTrue(ex.message!!.contains("rate-limit.enabled=false"), ex.message)
    }

    @Test
    fun `운영 프로필 + LLM on + 전역 예산 설정됨 이면 정상`() {
        assertDoesNotThrow {
            LlmBudgetGuard.validate(
                llmEnabled = true, rateLimitEnabled = true, globalPerDay = 300, activeProfiles = setOf("stg"),
            )
        }
    }

    @Test
    fun `local-test 프로필은 무제한 허용(globalPerDay 0 이어도 통과)`() {
        assertDoesNotThrow {
            LlmBudgetGuard.validate(true, rateLimitEnabled = true, globalPerDay = 0, activeProfiles = setOf("test"))
        }
        assertDoesNotThrow {
            LlmBudgetGuard.validate(true, rateLimitEnabled = false, globalPerDay = 0, activeProfiles = setOf("local"))
        }
    }

    @Test
    fun `LLM 기능이 꺼져 있으면 검증하지 않음`() {
        assertDoesNotThrow {
            LlmBudgetGuard.validate(llmEnabled = false, rateLimitEnabled = false, globalPerDay = 0, activeProfiles = setOf("prod"))
        }
    }

    @Test
    fun `프로필 미지정(기본) 운영으로 간주 — globalPerDay 0 이면 실패`() {
        assertThrows(IllegalStateException::class.java) {
            LlmBudgetGuard.validate(true, rateLimitEnabled = true, globalPerDay = 0, activeProfiles = emptySet())
        }
    }
}
