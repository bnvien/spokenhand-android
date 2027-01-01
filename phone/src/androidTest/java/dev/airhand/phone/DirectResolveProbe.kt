package dev.airhand.phone

import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * Lab only, free, dispatches nothing. Android's call service can handle the action even when the Phone app cannot.
 * Report what [DirectHands.prepare] decides with the Phone app named, no app named, or a missing app.
 */
internal class DirectResolveProbe(private val context: Context, private val report: Bundle) {
    fun run() {
        val pm = context.packageManager
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .associate { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val hands = DirectHands(context) { name -> launchers.entries.singleOrNull { it.key.equals(name, true) }?.value }
        fun describe(app: String) = when (val r = hands.prepare(Act.Request("android.intent.action.CALL", "tel:5550142", app, "", emptyList(), true))) {
            is DirectHands.Prepared -> "prepared target=" + r.target + " fellback=" + r.missing.isNotEmpty() + " chooser=" + r.chooser
            is DirectHands.Refused -> "refused=" + r.refusal.code + " check=" + r.check
        }
        report.putString("named", describe("Phone"))
        report.putString("none", describe(""))
        report.putString("missing", describe("Not An App"))
    }
}
