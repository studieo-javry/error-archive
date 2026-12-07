package org.studieojavry.sharederror.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.access.AccessDeniedHandler
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [ViewerReadOnlyFilter] 회귀 — 리뷰어(ROLE_VIEWER) 세션은 변경 메서드만 403,
 * 읽기 메서드와 비-VIEWER 는 모두 통과.
 */
class ViewerReadOnlyFilterTest {

    /** accessDeniedHandler 호출 여부를 기록하는 스텁(= 403 차단됨). */
    private class RecordingHandler : AccessDeniedHandler {
        var denied = false
        override fun handle(req: HttpServletRequest, res: HttpServletResponse, ex: AccessDeniedException) {
            denied = true
            res.status = 403
        }
    }

    @AfterEach
    fun clear() = SecurityContextHolder.clearContext()

    private fun authenticate(vararg roles: String) {
        val authorities = roles.map { SimpleGrantedAuthority(it) }
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("12", null, authorities)
    }

    /** 필터 실행 후 "체인이 진행됐는가(=허용)"를 반환. 차단이면 false. */
    private fun runFilter(method: String, path: String = "/api/v1/error-cases"): Boolean {
        val handler = RecordingHandler()
        val filter = ViewerReadOnlyFilter(handler)
        val chain = MockFilterChain()
        filter.doFilter(MockHttpServletRequest(method, path), MockHttpServletResponse(), chain)
        // 차단 시 chain.doFilter 가 호출되지 않아 request 가 null 로 남는다.
        return !handler.denied && chain.request != null
    }

    @Test
    fun `VIEWER 의 POST PUT PATCH DELETE 는 모두 403 차단`() {
        authenticate("ROLE_VIEWER")
        for (m in listOf("POST", "PUT", "PATCH", "DELETE")) {
            assertFalse(runFilter(m), "$m 는 차단돼야 함")
        }
    }

    @Test
    fun `VIEWER 의 GET HEAD OPTIONS 읽기는 통과`() {
        authenticate("ROLE_VIEWER")
        for (m in listOf("GET", "HEAD", "OPTIONS")) {
            assertTrue(runFilter(m), "$m 는 통과돼야 함")
        }
    }

    @Test
    fun `일반 사용자(권한 없음)의 POST 는 통과`() {
        authenticate() // ROLE_* 없음 = 일반 로그인 사용자
        assertTrue(runFilter("POST"))
    }

    @Test
    fun `게스트(ROLE_GUEST)의 POST 는 이 필터가 막지 않는다`() {
        authenticate("ROLE_GUEST")
        assertTrue(runFilter("POST"))
    }

    @Test
    fun `미인증 POST 는 통과(뒤따르는 인가 규칙이 401 처리)`() {
        // SecurityContext 비어 있음
        assertTrue(runFilter("POST"))
    }
}
