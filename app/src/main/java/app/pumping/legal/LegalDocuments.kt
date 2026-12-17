package app.pumping.legal

import android.content.Context
import android.content.Intent
import app.pumping.BuildConfig
import java.security.MessageDigest

internal const val HOSTED_RELAY_ORIGIN = "https://arqs.voidpoint.us"

internal enum class LegalDocument(val title: String, val fileName: String) {
    TERMS("Terms of Service", "TERMS-OF-SERVICE.md"),
    PRIVACY("Privacy Policy", "PRIVACY-POLICY.md"),
    HEALTH("Consumer Health Data Privacy Policy", "CONSUMER_HEALTH_DATA_PRIVACY_POLICY.md");

    fun bytes(context: Context): ByteArray = context.assets.open("legal/$fileName").use { it.readBytes() }

    fun intent(context: Context) = Intent(context, LegalDocumentsActivity::class.java).putExtra("document", name)
}

/** Device-local authorization. Draft grants cannot authorize an ordinary release build. */
internal class RemoteAuthorizationStore(
    context: Context,
    private val allowDevelopmentGrants: Boolean = BuildConfig.DEBUG,
) {
    private val preferences = context.getSharedPreferences("remote-service-authorization", Context.MODE_PRIVATE)
    private val hostedVersion by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        for (document in LegalDocument.entries) {
            digest.update(digestBytes(document.bytes(context)))
        }
        digest.digest().hex()
    }

    private fun digestBytes(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun revision(origin: String) = if (origin == HOSTED_RELAY_ORIGIN) "hosted-draft-v1:$hostedVersion"
        else "custom-draft-v1"

    fun allows(origin: String): Boolean = allowDevelopmentGrants &&
        preferences.getString("revision:$origin", null) == revision(origin) &&
        preferences.getLong("authorized:$origin", 0L) > 0L

    fun grant(origin: String, terms: Boolean, collection: Boolean, sharing: Boolean) {
        check(allowDevelopmentGrants) { "Remote authorization is available for development review only." }
        require(collection && sharing && (terms == (origin == HOSTED_RELAY_ORIGIN)))
        check(preferences.edit()
            .putString("revision:$origin", revision(origin))
            .putLong("authorized:$origin", System.currentTimeMillis())
            .remove("withdrawn:$origin")
            .commit())
    }

    fun withdraw(origin: String) {
        check(preferences.edit()
            .remove("revision:$origin")
            .remove("authorized:$origin")
            .putLong("withdrawn:$origin", System.currentTimeMillis())
            .commit())
    }
}
