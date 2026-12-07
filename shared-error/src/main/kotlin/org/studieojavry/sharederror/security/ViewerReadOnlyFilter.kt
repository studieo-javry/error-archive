package org.studieojavry.sharederror.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.web.filter.OncePerRequestFilter

/**
 * 읽기 전용(reviewer) 세션 강제 필터.
 *
 * `ROLE_VIEWER` authority 를 가진 요청이 **변경 메서드(POST/PUT/PATCH/DELETE)** 를 호출하면
 * 403(ProblemDetail) 로 막는다. 안전 메서드(GET/HEAD/OPTIONS) 와 VIEWER 가 아닌 모든 요청은
 * 그대로 통과한다 — 이 필터는 "거부만 추가"할 뿐 기존 인가를 완화하지 않는다.
 *
 * 용도: 채용 담당자 "내 계정 둘러보기" 링크가 **소유자 계정을 읽기 전용으로** 노출한다.
 * VIEWER 토큰은 소유자 userId 를 subject 로 갖지만(워크스페이스 role 은 OWNER),
 * 이 필터가 HTTP 메서드 레벨에서 모든 쓰기를 막아 계정 데이터가 변형되지 않도록 보장한다.
 *
 * 등록: 인증 필터(InternalTokenAuthenticationFilter / BearerTokenAuthenticationFilter) **뒤** 에
 * 둬야 SecurityContext 가 채워진 뒤 평가된다. 인증이 없는 요청(SecurityContext 비어 있음)은
 * VIEWER 가 아니므로 통과하고, 뒤따르는 인가 규칙이 그대로 401/403 을 결정한다.
 */
class ViewerReadOnlyFilter(
    private val accessDeniedHandler: AccessDeniedHandler,
) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        if (isMutating(request.method) && isViewer()) {
            accessDeniedHandler.handle(
                request,
                response,
                AccessDeniedException("read-only reviewer session: ${request.method} ${request.requestURI} not allowed"),
            )
            return
        }
        filterChain.doFilter(request, response)
    }

    private fun isMutating(method: String): Boolean =
        method.equals("POST", ignoreCase = true) ||
            method.equals("PUT", ignoreCase = true) ||
            method.equals("PATCH", ignoreCase = true) ||
            method.equals("DELETE", ignoreCase = true)

    private fun isViewer(): Boolean {
        val auth = SecurityContextHolder.getContext().authentication
        return auth != null && auth.isAuthenticated &&
            auth.authorities.any { it.authority == ROLE_VIEWER }
    }

    companion object {
        const val ROLE_VIEWER = "ROLE_VIEWER"
    }
}
