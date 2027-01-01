package dev.airhand.phone

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.provider.Settings

/**
 * Which phone this is, in one line for the planner and the voice, from Android itself. Both know the differences between phones and their
 * surfaces; they only have to be told which one they work on. Nothing of the owner is in it: no name they gave the phone, no number, carrier
 * or account.
 */
internal object ThisPhone {
    /** Read once when the app starts. Empty in unit tests, and when Android says nothing. */
    @Volatile var line = ""

    fun read(context: Context): String = runCatching {
        val settings = context.contentResolver
        val given = runCatching { Settings.Global.getString(settings, Settings.Global.DEVICE_NAME) }.getOrNull()
        // Some makers keep the product's name here, for the day the owner's own is reset. No permission is asked for either.
        val kept = runCatching { Settings.Global.getString(settings, "default_device_name") }.getOrNull()
        val hinge = context.packageManager.hasSystemFeature("android.hardware.sensor.hinge_angle") ||
            context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) != null
        line(Build.MANUFACTURER, Build.MODEL, product(listOf(property("ro.product.marketname"), property("ro.config.marketing_name"), kept), given),
            Build.VERSION.RELEASE, oneUi(platform()), hinge)
    }.getOrDefault("")

    /** The first that is the product's name. What reads like the name the owner gave the phone, or could be it, is none. */
    fun product(names: List<String?>, given: String?): String? = names.firstOrNull { name ->
        !name.isNullOrBlank() && name.none { it == '\'' || it == '’' } && clean(name) == name.trim() && !name.trim().equals(given?.trim(), ignoreCase = true)
    }?.trim()

    /** Samsung counts its surface from 90000: 150100 is One UI 6.1. */
    fun oneUi(platform: Int?) = platform?.minus(90_000)?.takeIf { it >= 10_000 }?.let { "One UI ${it / 10_000}.${it % 10_000 / 100}" }

    /** What is missing is left out. */
    fun line(maker: String?, model: String?, product: String?, android: String?, surface: String?, foldable: Boolean): String {
        val brand = clean(maker).replaceFirstChar(Char::uppercase)
        val code = clean(model)
        val name = clean(product)
        val both = if (name.isEmpty()) code else if (code.isEmpty() || code == name) name else "$name ($code)"
        val phone = if (both.startsWith(brand, ignoreCase = true)) both else "$brand $both".trim()
        val facts = listOfNotNull(phone, clean(android).takeIf { it.isNotEmpty() }?.let { "Android $it" }, clean(surface), if (foldable) "foldable" else null).filter { it.isNotEmpty() }
        return if (phone.isEmpty()) "" else "This phone, from Android itself: ${facts.joinToString(", ")}."
    }

    private const val MOST = 40
    /** Only what a product or a version is written with. */
    private fun clean(text: String?) = text.orEmpty().filter { it.isLetterOrDigit() || it in " -+._/" }.trim().take(MOST).trim()

    private fun platform(): Int? = runCatching { Build.VERSION::class.java.getDeclaredField("SEM_PLATFORM_INT").getInt(null) }.getOrNull()
    private fun property(name: String): String? = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String
    }.getOrNull()
}
