package com.medbox.app.nativeapp.sync.cloud

private const val INVALID = "登录码无效或已过期，请重新生成"
private val secretPattern = Regex("[A-Za-z0-9_-]{43}")
private val devicePattern = Regex("[A-Za-z0-9._-]{8,80}")

class LoginTicket(name: String, val deviceId: String, val issued: Long = System.currentTimeMillis()) {
    val device = name.replace(':', ' ').filterNot(Char::isISOControl).trim().take(50).ifBlank { "Android 设备" }
    val token = CloudCrypto.randomSecretBase64Url()
    val secret = CloudCrypto.randomSecretBase64Url()
    val qr = listOf("xyh-login", issued, CloudCrypto.sha256Base64Url(token), secret, device, deviceId).joinToString(":")
    fun checkTime(now: Long = System.currentTimeMillis()) {
        require(issued in (now - 120_000)..(now + 30_000)) { INVALID }
    }
}

class LoginRequest private constructor(val digest: String, val secret: String, val device: String, val deviceId: String) {
    companion object {
        fun parse(code: String, now: Long = System.currentTimeMillis()): LoginRequest {
            require(code.length <= 300) { INVALID }
            val parts = code.split(':')
            require(parts.size in 5..6 && parts[0] == "xyh-login") { INVALID }
            val issued = parts[1].toLongOrNull() ?: throw IllegalArgumentException(INVALID)
            require(issued in (now - 120_000)..(now + 30_000)) { INVALID }
            require(parts[2].matches(secretPattern) && parts[3].matches(secretPattern)) { INVALID }
            val id = parts.getOrNull(5).orEmpty()
            require(id.isEmpty() || id.matches(devicePattern)) { INVALID }
            val name = parts[4].trim().take(50).ifBlank { "新设备" }
            require(name.none { it.isISOControl() || it.category == CharCategory.FORMAT }) { INVALID }
            return LoginRequest(parts[2], parts[3], name, id)
        }
    }
}
