package com.scoopai.tools.http

/** Immutable, resolved proxy policy for every JDK HttpClient the engine creates. */
public sealed interface ProxyConfig {
    /** Never use a proxy, even when the JVM has proxy system properties set. */
    public data object Direct : ProxyConfig

    /** Leave the JDK default ProxySelector in charge. */
    public data object System : ProxyConfig

    /** Explicit HTTP proxy. [username] without [password] means an empty password. */
    public data class Custom(
        val host: String,
        val port: Int,
        val username: String? = null,
        val password: String? = null,
        val nonProxyHosts: List<String> = emptyList(),
    ) : ProxyConfig {
        override fun toString(): String = "Custom(" +
            "host=$host, port=$port, " +
            "username=${if (username.isNullOrBlank()) "<unset>" else "<set>"}, " +
            "password=${if (password.isNullOrBlank()) "<unset>" else "<set>"})"
    }

    public companion object {
        /** Engine default when the host passes nothing: the legacy JDK behavior. */
        public val DEFAULT: ProxyConfig = System
    }
}

/** Parser for the scoop config.json proxy value, shared by hosts and the CLI. */
public object ScoopProxyParser {
    /** Parsed proxy value or a reason why the raw string is unusable. */
    public sealed interface Result {
        public data class Ok(val config: ProxyConfig) : Result
        public data class Invalid(val raw: String, val reason: String) : Result
    }

    /**
     * Parse "" / "default" as [ProxyConfig.System], "none" as [ProxyConfig.Direct],
     * and "[user:pass@]host:port" as [ProxyConfig.Custom]. Escaped `\@` and `\:`
     * in credentials are unescaped. Never throws.
     */
    public fun parse(raw: String?): Result {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value == "default") return Result.Ok(ProxyConfig.System)
        if (value == "none") return Result.Ok(ProxyConfig.Direct)

        val at = indexOfUnescaped(value, '@')
        val credentials = if (at >= 0) value.substring(0, at) else null
        val address = if (at >= 0) value.substring(at + 1) else value
        if (credentials.equals("currentuser", ignoreCase = true)) {
            return Result.Invalid(raw.orEmpty(), "integrated credentials are not supported")
        }
        if (at >= 0 && address.isEmpty()) return Result.Invalid(raw.orEmpty(), "missing host and port")

        val colon = address.lastIndexOf(':')
        if (colon <= 0 || colon == address.length - 1) {
            return Result.Invalid(raw.orEmpty(), "expected host:port")
        }
        val host = address.substring(0, colon)
        val port = address.substring(colon + 1).toIntOrNull()
            ?: return Result.Invalid(raw.orEmpty(), "port must be numeric")
        if (port !in 1..65535) return Result.Invalid(raw.orEmpty(), "port out of range")
        if (!validHost(host)) return Result.Invalid(raw.orEmpty(), "invalid host")

        val username: String?
        val password: String?
        if (credentials.isNullOrBlank()) {
            username = null
            password = null
        } else {
            val separator = indexOfUnescaped(credentials, ':')
            username = unescape(if (separator >= 0) credentials.substring(0, separator) else credentials)
            if (username.isBlank()) return Result.Invalid(raw.orEmpty(), "password without username")
            password = if (separator >= 0) unescape(credentials.substring(separator + 1)) else null
        }
        return Result.Ok(ProxyConfig.Custom(host, port, username, password))
    }

    /** Strict constructor for hosts that already have structured input. */
    public fun custom(
        host: String,
        port: Int,
        username: String? = null,
        password: String? = null,
    ): Result {
        if (port !in 1..65535) return Result.Invalid(host, "port out of range")
        if (!validHost(host)) return Result.Invalid(host, "invalid host")
        if (!username.isNullOrBlank() && password != null) {
            return Result.Ok(ProxyConfig.Custom(host, port, username, password.ifBlank { "" }))
        }
        if (username.isNullOrBlank() && password != null) {
            return Result.Invalid(host, "password without username")
        }
        return Result.Ok(ProxyConfig.Custom(host, port, username?.takeIf { it.isNotBlank() }, null))
    }

    private fun validHost(host: String): Boolean =
        host.isNotBlank() && host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }

    private fun indexOfUnescaped(value: String, delimiter: Char): Int {
        var escaped = false
        for (index in value.indices) {
            when {
                escaped -> escaped = false
                value[index] == '\\' -> escaped = true
                value[index] == delimiter -> return index
            }
        }
        return -1
    }

    private fun unescape(value: String): String = Regex("\\\\([@:])").replace(value, "$1")
}
