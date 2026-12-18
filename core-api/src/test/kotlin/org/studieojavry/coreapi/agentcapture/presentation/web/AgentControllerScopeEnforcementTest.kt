package org.studieojavry.coreapi.agentcapture.presentation.web

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * **scope 강제 누락 방지 — 아키텍처 fitness 테스트(빌드 가드).**
 *
 * 배경: agent 토큰 엔드포인트의 권한 검사는 `principal.requireScope(...)` 를 각 핸들러 **본문 첫 줄에 명령형으로**
 * 호출하는 방식이다(선언적 `@PreAuthorize` 아님). 즉 새 agent 엔드포인트를 추가하면서 `requireScope` 한 줄을
 * 빼먹으면 **스코프 검사 없이 열린다** — 멀티테넌트 비공개 데이터 누출 경로. 검사 누락이 전적으로 개발자 규율에
 * 의존한다.
 *
 * 이 테스트는 그 규율을 빌드 타임 불변식으로 바꾼다:
 *   "agentcapture.presentation.web 의 HTTP 핸들러 중 `AgentPrincipal` 을 받는 것은 반드시 `requireScope(` 를
 *    호출하거나, 명시적 사유와 함께 allowlist 에 등재돼야 한다."
 * → 새 agent 엔드포인트가 scope 검사를 빼먹으면 **빌드가 깨진다**(forget → fail-closed).
 *
 * 의존성 추가 없이(archunit 미도입) 소스 스캔으로 구현한다. `AgentPrincipal` 을 받지 않는 핸들러(사용자 세션
 * 기반 리뷰/바인딩 컨트롤러 등)는 agent-scope 모델 밖이라 대상에서 자동 제외된다.
 */
class AgentControllerScopeEnforcementTest {

    private val handlerAnno = Regex("""@(Get|Post|Put|Delete|Patch)Mapping""")
    private val classNameRe = Regex("""class (\w+Controller)""")
    private val funNameRe = Regex("""fun (\w+)\s*\(""")

    /** 주석을 먼저 제거한다 — 주석 처리된 `requireScope(` 가 가드를 속이지 못하게. */
    private fun stripComments(s: String): String =
        s.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""//[^\n]*"""), "")

    /**
     * scope 검사 없이 허용되는 agent-token 핸들러 — 추가 시 **반드시 사유를 적는다**.
     * - AgentSessionController.me: 자신의 토큰 신원(scopes 포함)을 에코할 뿐 특정 리소스 접근이 없음. 유효한
     *   agent 토큰이면 누구나 자기 신원을 볼 수 있어 별도 scope 가 필요 없다.
     */
    private val allowlist = setOf(
        "AgentSessionController.me",
    )

    private fun webSourceDir(): File {
        val rel = "src/main/kotlin/org/studieojavry/coreapi/agentcapture/presentation/web"
        return listOf(File(rel), File("core-api/$rel")).firstOrNull { it.isDirectory }
            ?: error("agent web 컨트롤러 소스 디렉터리를 찾지 못함(working dir=${File(".").absolutePath}) — 경로 변경?")
    }

    @Test
    fun `AgentPrincipal 핸들러는 requireScope 를 호출하거나 allowlist 에 있어야 한다`() {
        val dir = webSourceDir()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith("Controller.kt") }
            ?.sortedBy { it.name } ?: emptyList()
        assertTrue(files.isNotEmpty(), "스캔된 컨트롤러가 없음 — 경로 오류 의심")

        var agentHandlerCount = 0
        val violations = mutableListOf<String>()

        for (file in files) {
            val text = stripComments(file.readText())
            val className = classNameRe.find(text)?.groupValues?.get(1) ?: continue
            val annoStarts = handlerAnno.findAll(text).map { it.range.first }.toList()
            for (i in annoStarts.indices) {
                val start = annoStarts[i]
                val end = if (i + 1 < annoStarts.size) annoStarts[i + 1] else text.length
                val block = text.substring(start, end)
                val funName = funNameRe.find(block)?.groupValues?.get(1) ?: continue
                if (!block.contains("AgentPrincipal")) continue // agent-scope 대상 아님(사용자 세션 핸들러 등)
                agentHandlerCount++
                val key = "$className.$funName"
                val hasRequireScope = block.contains("requireScope(")
                if (!hasRequireScope && key !in allowlist) {
                    violations += key
                }
            }
        }

        // 스캔이 실제로 동작했는지 하한 확인(경로 miss 로 조용히 통과하는 것 방지).
        assertTrue(
            agentHandlerCount >= 10,
            "AgentPrincipal 핸들러를 $agentHandlerCount 개만 발견 — 스캔이 비정상(정상적으로 10+ 기대)",
        )
        assertTrue(
            violations.isEmpty(),
            "scope 검사가 없는 agent 엔드포인트 발견(requireScope 호출 누락, allowlist 미등재): $violations\n" +
                "→ 해당 핸들러에 principal.requireScope(AgentScopes.XXX) 를 추가하거나, 스코프가 불필요하면 " +
                "사유와 함께 allowlist 에 등재하세요.",
        )
    }
}
