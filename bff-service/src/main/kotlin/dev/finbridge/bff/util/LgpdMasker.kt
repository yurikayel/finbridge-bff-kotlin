package dev.finbridge.bff.util

/**
 * Masks sensitive Brazilian financial identifiers (LGPD data minimization for logs/responses).
 */
object LgpdMasker {
    private val nonDigits = Regex("\\D")
    private val cpfPattern = Regex("^\\d{11}$")
    private val maskedCpfPattern = Regex("^\\*\\*\\*\\.\\d{3}\\.\\d{3}-\\*\\*$")
    private val emailPattern = Regex("^([^@\\s]+)@([^@\\s]+)$")

    fun maskCpf(raw: String): String {
        val digits = raw.replace(nonDigits, "")
        if (!cpfPattern.matches(digits)) return "***"
        return "***.${digits.substring(3, 6)}.${digits.substring(6, 9)}-**"
    }

    fun maskAccountNumber(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length <= 3) return "***"
        val suffix = trimmed.takeLast(3)
        return "*".repeat(trimmed.length - 3) + suffix
    }

    fun maskPixKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "***"
        if (isAlreadyMasked(trimmed)) return trimmed
        val emailMatch = emailPattern.matchEntire(trimmed)
        if (emailMatch != null) return maskEmail(emailMatch.groupValues[1], emailMatch.groupValues[2])
        val digits = trimmed.replace(nonDigits, "")
        if (cpfPattern.matches(digits)) return maskCpf(digits)
        if (trimmed.length <= 4) return "****"
        return "${trimmed.take(2)}***${trimmed.takeLast(2)}"
    }

    private fun isAlreadyMasked(value: String): Boolean =
        value == "***" || value == "****" || maskedCpfPattern.matches(value)

    private fun maskEmail(localPart: String, domain: String): String {
        val visible = if (localPart.length <= 2) localPart.take(1) else localPart.take(2)
        return "$visible***@$domain"
    }
}
