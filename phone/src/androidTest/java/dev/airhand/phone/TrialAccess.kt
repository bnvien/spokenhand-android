package dev.airhand.phone

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import dev.airhand.screenAvailable
import java.io.File
import java.security.KeyPairGenerator
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/** One approved synthetic request. No exported receiver, socket, cleartext key file or host proxy. */
internal class TrialAccess(private val context: Context, private val nonce: String) {
    init { require(Regex("[0-9a-f]{32}").matches(nonce)) }
    private val phone get() = context.applicationContext as PhoneApp
    private val vaults = KeySlot.entries.associateWith { DeviceKey(context, it) }
    private val vault = vaults.getValue(KeySlot.OPENAI)
    private val ownership = File(context.noBackupFilesDir, "trial-owner")
    private val offer = File(context.cacheDir, "$nonce.pub")
    private val reply = File(context.cacheDir, "$nonce.sealed")
    /** The key of a second company, a Claude planner's or Gemini's, sealed to the same offer and written before [reply]. */
    private fun second(slot: KeySlot) = File(context.cacheDir, "$nonce.${slot.name.lowercase()}.sealed")
    private val replies = listOf(reply, second(KeySlot.ANTHROPIC), second(KeySlot.GOOGLE))

    fun cleanup() {
        val marker = if (ownership.isFile) ownership.readLines() else emptyList()
        if (marker.isNotEmpty()) {
            check(marker.first() == nonce)
            vaults.values.forEach { it.eraseStoredKey() }
            // Host interruption may kill the original instrumentation before its finally block.
            if (marker.getOrNull(1) == "pipeline") {
                FasterPlannerProbe.restore(context, marker[2])
            } else if (marker.getOrNull(1) == "typed") {
                phone.shareScreen = false
                check(context.getSharedPreferences("floating", Context.MODE_PRIVATE).edit()
                    .putBoolean("on", false).commit())
            }
            phone.flushOptions()
        }
        (replies + offer + File(context.cacheDir, "$nonce.cancel") + File(context.cacheDir, "$nonce.pcm")).forEach { check(!it.exists() || it.delete()) }
        check(vaults.values.none { it.configured })
        if (marker.isNotEmpty()) check(ownership.delete())
    }

    /** The OpenAI key and that of [other], sealed to the same one-time offer. */
    private fun receive(other: KeySlot?): Pair<ByteArray, ByteArray?> {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
        offer.writeText(Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP))
        val limit = SystemClock.elapsedRealtime() + 50_000
        while (reply.length() < 384 && SystemClock.elapsedRealtime() < limit) Thread.sleep(60)
        check(reply.length() == 384L && context.screenAvailable())
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        cipher.init(Cipher.DECRYPT_MODE, pair.private, OAEPParameterSpec("SHA-256",
            "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
        val main = cipher.doFinal(reply.readBytes())
        if (other == null) return main to null
        check(second(other).length() == 384L)
        return main to cipher.doFinal(second(other).readBytes())
    }

    fun checkMicrophone() {
        check(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_DENIED)
    }

    private fun reportUsage(report: Bundle, calls: List<TrialMeter.Call>) =
        report.putString("usage", "${calls.size},${calls.sumOf { it.input }},${calls.sumOf { it.output }},${calls.sumOf { it.ms }}")

    fun run(report: Bundle, live: Boolean, agent: AgentTrial? = null, spoken: FasterPlannerProbe? = null, google: Boolean = false, voice: (() -> Unit)? = null) {
        if (spoken != null) checkMicrophone()
        check(vaults.values.none { it.configured } && !ownership.exists() && !offer.exists() && replies.none { it.exists() })
        val access = AccessWindow(SystemClock::elapsedRealtime, context::screenAvailable)
        // The one decision of "direct" is the only call it may make.
        val meter = TrialMeter(spoken?.cap ?: agent?.cap ?: DIRECT, most = agent?.limit ?: if (voice == null) 1 else Int.MAX_VALUE, only = agent?.model)
        try {
            spoken?.boundary()
            ownership.writeText(when {
                spoken != null -> "$nonce\npipeline\n${spoken.snapshot()}"
                agent != null -> "$nonce\ntyped"
                else -> nonce
            })
            if (agent != null) check(live && voice != null)
            val other = if (google) KeySlot.GOOGLE else KeySlot.ANTHROPIC.takeIf { agent?.anthropic == true || spoken?.anthropic == true }
            val (key, second) = receive(other)
            try {
                check(live || key.contentEquals(("sk-" + nonce).toByteArray()))
                vault.save(key)
                if (other != null) vaults.getValue(other).save(checkNotNull(second))
            } finally {
                key.fill(0)
                second?.fill(0)
            }
            meter.start()
            val api = OpenAI(vault, NextNetwork.of(phone))
            val command by lazy { Route.request("Find the Space Needle in Seattle and draft a message with its address.", "") }
            fun ask(access: AccessWindow) = api.small(checkNotNull(EngineJson.read(Decisions.request(command).toString())), access,
                Helper(ServiceTier.DEFAULT), general = false)
            var clock = 0L
            val expired = AccessWindow({ clock }, context::screenAvailable)
            clock = AccessWindow.LIFETIME
            val refused = runCatching { ask(expired) }
            check(refused.exceptionOrNull() is IllegalStateException && meter.calls().isEmpty())
            if (voice != null) {
                check(live)
                voice()
                if (spoken != null) check(report.containsKey("pipeline"))
                else if (agent != null) check(report.containsKey("state"))
                else check(report.getString("verified") == if (google) "quick" else "voice-call")
            } else if (live) {
                val answer = ask(access)
                val place = Decisions.plan(command, answer)
                check(Route.words(place.name).removePrefix("the ") == "space needle" &&
                    Route.words(place.area) == "seattle")
                check(runCatching { ask(access) }.exceptionOrNull() is Blocked)
                check(meter.calls().size == 1)
                report.putString("verified", "place-and-locality")
            } else vault.authorize(access) { check(it.contentEquals(("sk-" + nonce).toByteArray())) }
            report.putString("expired", "refused")
        } catch (e: Blocked) {
            report.putString("blocked", e.explanation)
            throw e
        } finally {
            access.close()
            meter.stop()
            try {
                if (spoken != null) spoken.usage(meter.calls())
                else if (agent != null) agent.usage(meter.calls())
                else reportUsage(report, meter.calls())
            } finally {
                cleanup()
                report.putString("cleanup", "removed")
            }
        }
    }

    private companion object { const val DIRECT = 40_000L }
}
