package org.studieojavry.coreapi.errorcase.case.config

import org.springframework.beans.factory.InitializingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

/**
 * LLM 비용 가드의 **fail-safe 기동 검증**.
 *
 * 배경: [LlmRateLimitProperties.globalPerDay] 의 기본값은 `0`(= 무제한)이라, overlay 에서 명시적으로 켜지
 * 않으면 **전역 일일 예산 차단밸브가 조용히 OFF** 인 채로 운영에 뜰 수 있다(설정 누락 = 비용 폭주 리스크).
 * 안전장치의 기본값은 "열림"이 아니라 "닫힘"이어야 하고, 비용 가드는 설정 누락 시 침묵하는 대신 **시끄럽게
 * 실패**해야 한다 — 그래서 LLM 기능이 켜진 운영 프로필에서 예산 밸브(또는 리미터 자체)가 꺼져 있으면 기동을
 * 중단시킨다. local/test 프로필은 무제한을 허용(개발 편의·Redis 없는 테스트).
 *
 * LLM 기능이 꺼져 있으면(`llm.enabled=false`) 이 빈 자체가 등록되지 않는다(@ConditionalOnProperty).
 */
@Component
@ConditionalOnProperty(prefix = "llm", name = ["enabled"], havingValue = "true")
class LlmBudgetGuard(
    private val rateLimit: LlmRateLimitProperties,
    private val environment: Environment,
) : InitializingBean {

    override fun afterPropertiesSet() {
        validate(
            llmEnabled = true, // @ConditionalOnProperty 로 이 빈은 llm.enabled=true 일 때만 존재
            rateLimitEnabled = rateLimit.enabled,
            globalPerDay = rateLimit.globalPerDay,
            activeProfiles = environment.activeProfiles.toSet(),
        )
    }

    companion object {
        /** 이 프로필들에서는 무제한(예산 밸브 OFF)을 허용한다 — 개발 편의, Redis 없는 테스트. */
        val UNBOUNDED_OK_PROFILES = setOf("local", "test")

        /**
         * 운영 프로필에서 LLM 비용 가드가 유효한지 검증한다. 위반 시 [IllegalStateException] 으로 기동 중단.
         * pure 함수 — Spring 컨텍스트 없이 단위 테스트 가능.
         */
        fun validate(llmEnabled: Boolean, rateLimitEnabled: Boolean, globalPerDay: Int, activeProfiles: Set<String>) {
            if (!llmEnabled) return
            val unboundedAllowed = activeProfiles.any { it in UNBOUNDED_OK_PROFILES }
            if (unboundedAllowed) return

            if (!rateLimitEnabled) {
                throw IllegalStateException(
                    "llm.enabled=true 인데 llm.rate-limit.enabled=false (리미터 자체가 꺼짐). " +
                        "운영 프로필에서는 LLM 남용·비용 폭주를 막기 위해 레이트 리미터를 켜야 합니다 " +
                        "(local/test 프로필만 무제한 허용). active=$activeProfiles",
                )
            }
            if (globalPerDay <= 0) {
                throw IllegalStateException(
                    "llm.enabled=true 인데 llm.rate-limit.global-per-day=$globalPerDay (<=0, 전역 예산 밸브 OFF). " +
                        "운영 프로필에서는 LLM 비용 폭주를 막기 위해 전역 일일 예산을 1 이상으로 설정해야 합니다 " +
                        "(local/test 프로필만 무제한 허용). active=$activeProfiles",
                )
            }
        }
    }
}
