package cadence.web

import jakarta.ws.rs.container.ContainerRequestContext
import jakarta.ws.rs.container.ContainerRequestFilter
import jakarta.ws.rs.container.ContainerResponseContext
import jakarta.ws.rs.container.ContainerResponseFilter
import jakarta.ws.rs.container.PreMatching
import jakarta.ws.rs.core.Response
import java.net.URI

/**
 * Stops other websites from using the app through the owner's browser: requests must name a known
 * host, and changes must come from the app's own pages.
 */
@PreMatching
class BrowserGuard(private val allowedHosts: Set<String>) :
    ContainerRequestFilter, ContainerResponseFilter {
    override fun filter(request: ContainerRequestContext) {
        if (request.uriInfo.requestUri.host !in allowedHosts) return refuse(request)
        if (request.method in setOf("GET", "HEAD")) return
        val site = request.getHeaderString("Sec-Fetch-Site")
        val origin = request.getHeaderString("Origin")
        val ours =
            if (site != null) site == "same-origin"
            else
                origin != null &&
                    runCatching { URI(origin).authority }.getOrNull() ==
                        request.getHeaderString("Host")
        if (!ours) refuse(request)
    }

    private fun refuse(request: ContainerRequestContext) {
        request.abortWith(Response.status(403).type("text/plain").entity("Refused.").build())
    }

    override fun filter(request: ContainerRequestContext, response: ContainerResponseContext) {
        response.headers.apply {
            putSingle(
                "Content-Security-Policy",
                "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; " +
                    "connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'",
            )
            putSingle("Cache-Control", "no-store")
            putSingle("Referrer-Policy", "same-origin")
            putSingle("X-Content-Type-Options", "nosniff")
        }
    }
}
