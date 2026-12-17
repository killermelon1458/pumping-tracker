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

    private fun revision(origin: String) = if (origin == HOSTED_RELAY_ORIGIN) "hosted-draft-v1" else "custom-draft-v1"

    fun allows(origin: String): Boolean {
        if (!allowDevelopmentGrants) return false
        val saved = preferences.all
        val accepted = saved["revision:$origin"] as? String
        if ((saved["authorized:$origin"] as? Long ?: 0L) <= 0L) return false
        if (origin != HOSTED_RELAY_ORIGIN) return accepted == revision(origin)
        return if (accepted == revision(origin)) {
            (saved["document-digest:$origin"] as? String)?.matches(Regex("[a-f0-9]{64}")) == true
        } else accepted == "hosted-draft-v1:413bad428407ca643b0de21b00d7407e26f7e712208a6b657896f3f3d7d230d4"
    }

    fun deferred(origin: String) =
        preferences.all["deferred:$origin"] == revision(origin)

    fun defer(origin: String) {
        check(preferences.edit().putString("deferred:$origin", revision(origin)).commit())
    }

    fun grant(origin: String, terms: Boolean, collection: Boolean, sharing: Boolean) {
        check(allowDevelopmentGrants) { "Remote authorization is available for development review only." }
        require(collection && sharing && (terms == (origin == HOSTED_RELAY_ORIGIN)))
        val acceptedAt = System.currentTimeMillis()
        val editor = preferences.edit()
            .putString("revision:$origin", revision(origin))
            .putString("document-digest:$origin", hostedVersion)
            .putLong("authorized:$origin", acceptedAt)
            .remove("deferred:$origin")
        // Keep the scope, revision and original evidence even if the active grant changes later.
        val prior = preferences.all
        val priorAt = prior["authorized:$origin"] as? Long
        val priorRevision = prior["revision:$origin"] as? String
        if (priorAt != null && priorRevision != null) {
            val digest = prior["document-digest:$origin"] as? String ?: priorRevision.substringAfter(':', "")
            editor.putString("acceptance:$origin:$priorAt", "$priorRevision:$digest")
        }
        check(editor.putString("acceptance:$origin:$acceptedAt", "${revision(origin)}:$hostedVersion").commit())
    }

    fun withdraw(origin: String) {
        check(preferences.edit()
            .remove("revision:$origin")
            .remove("authorized:$origin")
            .putLong("withdrawn:$origin", System.currentTimeMillis())
            .commit())
    }
}
