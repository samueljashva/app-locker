package dev.applocker.data

import android.util.Base64
import dev.applocker.crypto.CredentialType
import dev.applocker.crypto.FailureState
import dev.applocker.crypto.StoredCredential
import org.json.JSONArray
import org.json.JSONObject

/** AppConfig <-> JSON bytes (platform org.json, no extra dependencies). Encrypted by SecureStore. */
object ConfigCodec {
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    fun encode(c: AppConfig): ByteArray = JSONObject().apply {
        put("v", c.version)
        put("global", failure(c.globalFailure))
        put("apps", JSONArray().apply { c.apps.values.forEach { put(app(it)) } })
        put("log", JSONArray().apply {
            c.log.forEach { put(JSONObject().put("t", it.at).put("k", it.key)) }
        })
    }.toString().toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): AppConfig {
        val o = JSONObject(String(bytes, Charsets.UTF_8))
        val apps = LinkedHashMap<String, AppLockEntry>()
        val arr = o.getJSONArray("apps")
        for (i in 0 until arr.length()) {
            val e = app(arr.getJSONObject(i))
            apps[e.packageName] = e
        }
        val log = ArrayList<LogEntry>()
        val la = o.optJSONArray("log")
        if (la != null) {
            for (i in 0 until la.length()) {
                val item = la.getJSONObject(i)
                log.add(LogEntry(item.getLong("t"), item.getString("k")))
            }
        }
        return AppConfig(o.getInt("v"), failure(o.getJSONObject("global")), apps, log)
    }

    private fun failure(f: FailureState) = JSONObject()
        .put("n", f.failures).put("d", f.delayMs)
        .put("w", f.lockedAtWall).put("e", f.lockedAtElapsed).put("b", f.bootId)

    private fun failure(o: JSONObject) = FailureState(
        o.getInt("n"), o.getLong("d"), o.getLong("w"), o.getLong("e"), o.getInt("b")
    )

    private fun app(e: AppLockEntry): JSONObject {
        val o = JSONObject()
        o.put("pkg", e.packageName)
        o.put("type", e.credential.type.name)
        o.put("salt", b64(e.credential.salt))
        o.put("it", e.credential.iterations)
        o.put("tag", b64(e.credential.tag))
        o.put("relock", e.relock.name)
        o.put("mins", e.relockMinutes)
        o.put("fail", failure(e.failure))
        o.put("pl", e.pinLength)
        val iv = e.bioIv
        val blob = e.bioBlob
        if (iv != null && blob != null) {
            o.put("bi", b64(iv))
            o.put("bb", b64(blob))
        }
        return o
    }

    private fun app(o: JSONObject): AppLockEntry {
        val bi = o.optString("bi", "")
        val bb = o.optString("bb", "")
        return AppLockEntry(
            packageName = o.getString("pkg"),
            credential = StoredCredential(
                CredentialType.valueOf(o.getString("type")),
                unb64(o.getString("salt")), o.getInt("it"), unb64(o.getString("tag"))
            ),
            relock = RelockPolicy.valueOf(o.getString("relock")),
            relockMinutes = o.getInt("mins"),
            failure = failure(o.getJSONObject("fail")),
            pinLength = o.optInt("pl", 0),
            bioIv = if (bi.isNotEmpty() && bb.isNotEmpty()) unb64(bi) else null,
            bioBlob = if (bi.isNotEmpty() && bb.isNotEmpty()) unb64(bb) else null
        )
    }
}
