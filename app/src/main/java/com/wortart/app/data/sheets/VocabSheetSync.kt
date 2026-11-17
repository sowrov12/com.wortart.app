package com.wortart.app.data.sheets

import android.content.Context
import com.wortart.app.data.local.WortArtDatabase
import com.wortart.app.data.local.entity.VocabEntity
import com.wortart.app.data.local.entity.WordCategories
import com.wortart.app.data.local.seed.VocabSeeder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date

/** What a check of the sheets did, in words the learner can read. */
class SyncOutcome(val updated: Boolean, val ok: Boolean, val message: String)

/**
 * Keeps the word list in step with the two sheets (the verb list and the workbook with adjectives,
 * adverbs, prepositions, conjunctions and modal verbs).
 *
 * The sheets are downloaded when the app starts and when it comes back after a while; when something
 * changed, all cards are built again and replace the old ones (favorites stay). When one of the two
 * files cannot be read, the words of that file stay as they were and the other file is still applied.
 * Both files must be shared with "Anyone with the link".
 */
class VocabSheetSync(context: Context, private val db: WortArtDatabase) {

    private val prefs = context.applicationContext.getSharedPreferences("wortart_sheet_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()

    /** The result of the last check, or a hint if there was none yet. */
    fun lastStatus(): String = prefs.getString(KEY_STATUS, null) ?: "Not checked yet. Tap to check the sheets."

    /** Makes the next check rebuild the cards even if the sheets did not change. */
    fun forget() {
        prefs.edit().remove(KEY_SIGNATURE).putBoolean(KEY_OK, false).apply()
    }

    /**
     * Checks the sheets. Without [force] a check that happened a few minutes ago is not repeated.
     */
    suspend fun sync(force: Boolean): SyncOutcome = lock.withLock {
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (!force && prefs.getBoolean(KEY_OK, false) && now - prefs.getLong(KEY_CHECKED, 0L) < MIN_INTERVAL_MS) {
                return@withContext SyncOutcome(false, true, lastStatus())
            }
            val outcome = try {
                doSync()
            } catch (e: Exception) {
                SyncOutcome(false, false, "Error: ${e.javaClass.simpleName}: ${e.message}")
            }
            val text = outcome.message + " (" +
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date()) + ")"
            prefs.edit()
                .putString(KEY_STATUS, text)
                .putBoolean(KEY_OK, outcome.ok)
                .putLong(KEY_CHECKED, now)
                .apply()
            SyncOutcome(outcome.updated, outcome.ok, text)
        }
    }

    private class Download(val bytes: ByteArray?, val problem: String)

    private class HttpResult(val code: Int, val bytes: ByteArray?)

    private suspend fun doSync(): SyncOutcome {
        val verbDownload = download(VERB_FILE_ID)
        val bookDownload = download(WORKBOOK_ID)
        val verbBytes = verbDownload.bytes
        val bookBytes = bookDownload.bytes
        if (verbBytes == null && bookBytes == null) {
            return SyncOutcome(
                false, false,
                "Could not read the sheets. Verb list: ${verbDownload.problem} Workbook: ${bookDownload.problem}",
            )
        }

        val signature = "${VocabSeeder.SEED_VERSION}:" +
            (verbBytes?.let { sha256(it) } ?: "-") + (bookBytes?.let { sha256(it) } ?: "-")
        val dao = db.vocabDao()
        if (prefs.getString(KEY_SIGNATURE, null) == signature && dao.count() > 0) {
            return SyncOutcome(false, true, "Up to date: ${dao.count()} words match the sheets.")
        }

        var verbs: List<Map<String, String>>? = null
        var book: Map<String, SheetRows>? = null
        for (bytes in listOfNotNull(verbBytes, bookBytes)) {
            if (SheetFiles.isWorkbook(bytes)) {
                val sheets = SheetFiles.readWorkbook(bytes)
                if (sheets.containsKey("Adverbien")) {
                    book = sheets
                } else {
                    sheets.values.firstOrNull()?.let { verbs = SheetFiles.withHeader(it) }
                }
            } else {
                verbs = SheetFiles.withHeader(SheetFiles.parseCsv(String(bytes, Charsets.UTF_8)))
            }
        }
        val verbRows = verbs
        val sheets = book
        val problems = ArrayList<String>()
        if (verbRows == null || verbRows.isEmpty()) problems.add("verb list (${verbDownload.problem.ifEmpty { "no rows found" }})")
        if (sheets == null) problems.add("workbook (${bookDownload.problem.ifEmpty { "no sheet named Adverbien found" }})")
        if (verbRows.isNullOrEmpty() && sheets == null) {
            return SyncOutcome(false, false, "Could not read the sheets: " + problems.joinToString("; "))
        }

        fun rowsOf(name: String, fallbackIndex: Int): SheetRows {
            val sheet = sheets?.get(name) ?: sheets?.values?.toList()?.getOrNull(fallbackIndex)
            return sheet.orEmpty().drop(1)
        }

        val fresh = VocabSheetImporter.build(
            SheetData(
                verbs = verbRows.orEmpty(),
                adjectives = rowsOf("Sheet1", 0),
                adverbs = rowsOf("Adverbien", 1),
                prepositions = rowsOf("Präpositionen", 2),
                conjunctions = rowsOf("Konjunktionen", 3),
                modalVerbs = rowsOf("Modalverben", 4),
            ),
        )

        // A file that could not be read keeps its words as they are on the phone.
        val kept = ArrayList<VocabEntity>()
        if (verbRows.isNullOrEmpty()) kept += dao.getByCategories(VERB_CATEGORIES)
        if (sheets == null) kept += dao.getByCategories(WORKBOOK_CATEGORIES)
        val freshWords = fresh.map { it.id }.toSet()
        val all = fresh + kept.filter { it.id !in freshWords }

        // A broken or half-empty sheet must not wipe the words on the phone.
        if (all.size < MIN_CARDS) {
            return SyncOutcome(false, false, "Only ${all.size} words could be built from the sheets, so nothing was changed.")
        }

        val favoriteWords = dao.getFavorites().map { it.word }.toSet()
        dao.replaceAll(all.map { if (it.word in favoriteWords) it.copy(isFavorite = true) else it })

        return if (problems.isEmpty()) {
            prefs.edit().putString(KEY_SIGNATURE, signature).apply()
            SyncOutcome(true, true, "Updated from the sheets: ${all.size} words.")
        } else {
            // Not saved as done, so the next check tries the missing file again.
            SyncOutcome(true, false, "Updated ${all.size} words, but not readable: " + problems.joinToString("; "))
        }
    }

    /** The file as bytes: first as a normal Drive download, then as a Google Sheets export. */
    private fun download(id: String): Download {
        val sources = listOf(
            "https://drive.google.com/uc?export=download&id=$id",
            "https://docs.google.com/spreadsheets/d/$id/export?format=xlsx",
            "https://docs.google.com/spreadsheets/d/$id/export?format=csv",
        )
        var firstProblem = ""
        for (source in sources) {
            val result = httpGet(source)
            val bytes = result.bytes
            val problem = when {
                result.code == -1 -> "no internet connection."
                bytes == null -> "Google refused the download (code ${result.code}). Share the file with “Anyone with the link”."
                bytes.isEmpty() -> "the file is empty."
                looksLikeWebPage(bytes) ->
                    "Google sent a web page, not the file. Share the file with “Anyone with the link”."
                else -> return Download(bytes, "")
            }
            if (firstProblem.isEmpty()) firstProblem = problem
        }
        return Download(null, firstProblem)
    }

    private fun looksLikeWebPage(bytes: ByteArray): Boolean {
        val head = String(bytes.copyOf(minOf(bytes.size, 64)), Charsets.UTF_8).trimStart().lowercase()
        return head.startsWith("<!doctype") || head.startsWith("<html")
    }

    private fun httpGet(address: String): HttpResult = try {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        try {
            val code = connection.responseCode
            HttpResult(code, if (code == 200) connection.inputStream.use { it.readBytes() } else null)
        } finally {
            connection.disconnect()
        }
    } catch (e: Exception) {
        HttpResult(-1, null)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        /** The verb list. */
        const val VERB_FILE_ID = "1psnoyQGLPO6Ez15qOQF-w_sbHJq91l8z"

        /** The workbook with adjectives, adverbs, prepositions, conjunctions and modal verbs. */
        const val WORKBOOK_ID = "1dSPnRhaCdSXdD7g7xzUSqQiT78EK6rBJ"

        const val KEY_SIGNATURE = "signature"
        const val KEY_STATUS = "status"
        const val KEY_OK = "ok"
        const val KEY_CHECKED = "checked"
        const val MIN_CARDS = 500
        const val MIN_INTERVAL_MS = 10 * 60 * 1000L

        val VERB_CATEGORIES = listOf(
            WordCategories.REGULAR_VERB, WordCategories.IRREGULAR_VERB, WordCategories.SEPARABLE_VERB,
        )
        val WORKBOOK_CATEGORIES = listOf(
            WordCategories.MODAL_VERB, WordCategories.ADJECTIVE, WordCategories.ADVERB,
            WordCategories.PREPOSITION, WordCategories.CONJUNCTION, WordCategories.QUESTION_WORD,
        )
    }
}
