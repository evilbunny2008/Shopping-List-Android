package dev.otherworld.shoppinglist.data.ocr

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.otherworld.shoppinglist.data.local.AppDatabase
import dev.otherworld.shoppinglist.domain.text.SmartInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.FileNotFoundException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** The item names a scanned line is checked against. They're all on the phone already. */
@Singleton
class KnownItems @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val json: Json,
    private val smartInput: SmartInput,
) {
    class Names(val own: List<String>, val common: List<String>, val smartInput: SmartInput)

    /** What's on the user's lists and in their areas' keywords, and the web app's keywords for their language. */
    suspend fun load(): Names = withContext(Dispatchers.IO) {
        Names(
            own = db.itemDao().allNames() + db.areaDao().getAll().flatMap { it.keywords },
            common = parsePack(json, pack(Locale.getDefault())),
            smartInput = smartInput,
        )
    }

    private fun pack(locale: Locale): String {
        for (name in packNames(locale)) {
            try {
                return context.assets.open("keywords/$name.json").use { it.readBytes().decodeToString() }
            } catch (_: FileNotFoundException) {
                // Not one of the languages there's a pack for.
            }
        }
        return "{}"
    }
}

/** The packs to look for, best first. They're named as in the web app (`resources/keywords`). */
internal fun packNames(locale: Locale): List<String> {
    val language = when (val code = locale.language) {
        "nb", "nn" -> "no"
        "iw" -> "he"
        else -> code
    }
    return listOf("${language}_${locale.country}", language, "en")
}

/** A pack is an object with an area to a key, and its keywords in one string, split by commas or lines. */
internal fun parsePack(json: Json, text: String): List<String> =
    json.parseToJsonElement(text).jsonObject.values
        .flatMap { it.jsonPrimitive.content.split(',', '\n') }
        .map(String::trim)
        .filter(String::isNotEmpty)
