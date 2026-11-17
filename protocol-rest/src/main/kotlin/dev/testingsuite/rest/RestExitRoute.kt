package dev.testingsuite.rest

import java.net.URI

/**
 * One call the application makes to another service, as the manifest knows it:
 * `POST {baseUri}/charge`. Tells the exit seam which exit point a concrete request belongs to.
 *
 * @param baseUri where the service lives, with the placeholders of the manifest already resolved
 *   (`${payment.url}` is known only after the application has started)
 */
public class RestExitRoute(
    public val exitPoint: String,
    public val method: String,
    baseUri: URI,
    pathTemplate: String,
) {
    private val scheme = baseUri.scheme.lowercase()
    private val host = baseUri.host.lowercase()
    private val port = portOf(baseUri)
    private val basePath = baseUri.rawPath.orEmpty().trimEnd('/')
    private val template = PathTemplate(pathTemplate)

    /** The path variables if [uri] called with [requestMethod] belongs to this route, otherwise null. */
    public fun match(requestMethod: String, uri: URI): Map<String, String>? {
        if (!method.equals(requestMethod, ignoreCase = true)) return null
        if (uri.scheme?.lowercase() != scheme || uri.host?.lowercase() != host || portOf(uri) != port) return null
        val path = uri.rawPath.orEmpty()
        if (!path.startsWith(basePath)) return null
        return template.match(path.substring(basePath.length))
    }

    public companion object {
        /** The id of a REST exit point: the manifest's group and point, such as `exit:rest:payment POST /charge`. */
        @JvmStatic
        public fun exitPoint(groupId: String, pointId: String): String = "$groupId $pointId"

        private fun portOf(uri: URI): Int = when {
            uri.port != -1 -> uri.port
            uri.scheme.equals("https", ignoreCase = true) -> 443
            else -> 80
        }
    }
}
