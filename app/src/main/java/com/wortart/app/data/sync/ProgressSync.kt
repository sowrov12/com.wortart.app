package com.wortart.app.data.sync

import android.content.Context
import com.google.firebase.firestore.FirebaseFirestore
import com.wortart.app.data.local.dao.UserStatsDao
import com.wortart.app.data.local.dao.VocabDao
import com.wortart.app.data.local.entity.UserStats
import com.wortart.app.data.remote.FirestorePaths
import com.wortart.app.domain.stats.ActivityHistory
import com.wortart.app.domain.stats.ActivityLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Saves the learning progress to the signed-in account when the phone is online, and brings it
 * back on a new phone. Progress is merged, never replaced: the larger number of each counter wins,
 * practice days and favorite words are added together. Nothing happens when nobody is signed in.
 */
class ProgressSync(
    private val statsDao: UserStatsDao,
    private val vocabDao: VocabDao,
    private val activityLog: ActivityLog,
    private val firestore: () -> FirebaseFirestore,
    private val currentUid: () -> String?,
    context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences("wortart_progress_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()

    /** Returns true when the progress was merged and saved. Without [force] a recent sync is not repeated. */
    suspend fun sync(force: Boolean = false): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            val uid = currentUid() ?: return@withContext false
            val now = System.currentTimeMillis()
            val recent = now - prefs.getLong(KEY_LAST, 0L) < MIN_INTERVAL_MS && prefs.getString(KEY_UID, null) == uid
            if (!force && recent) return@withContext false
            try {
                merge(uid)
                prefs.edit().putLong(KEY_LAST, now).putString(KEY_UID, uid).apply()
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    private suspend fun merge(uid: String) {
        val ref = firestore().collection(FirestorePaths.PROGRESS).document(uid)
        val snapshot = withTimeoutOrNull(TIMEOUT_MS) { ref.get().await() } ?: throw IOException("No answer from the server")
        val remote: Map<String, Any> = if (snapshot.exists()) snapshot.data.orEmpty() else emptyMap()

        fun number(key: String): Long = (remote[key] as? Number)?.toLong() ?: 0L

        val local = statsDao.get() ?: UserStats()
        val localCards = local.cardsPlayed.toLong()
        val localCorrect = (local.successRate * local.cardsPlayed).roundToInt().toLong()
        val cards = max(localCards, number("cardsPlayed"))
        val correct = min(max(localCorrect, number("correctAnswers")), cards)

        val remoteLast = (remote["lastPracticeDate"] as? Number)?.toLong()
        val lastDate = listOfNotNull(local.lastPracticeDate, remoteLast).maxOrNull()
        val localStreak = local.streakCount.toLong()
        val remoteStreak = number("streakCount")
        val streak = when {
            local.lastPracticeDate == remoteLast -> max(localStreak, remoteStreak)
            (local.lastPracticeDate ?: Long.MIN_VALUE) > (remoteLast ?: Long.MIN_VALUE) -> localStreak
            else -> remoteStreak
        }

        val merged = UserStats(
            streakCount = streak.toInt(),
            cardsPlayed = cards.toInt(),
            successRate = if (cards > 0) correct.toFloat() / cards else 0f,
            practiceTimeSeconds = max(local.practiceTimeSeconds, number("practiceTimeSeconds")),
            perfectPronunciations = max(local.perfectPronunciations.toLong(), number("perfectPronunciations")).toInt(),
            lastPracticeDate = lastDate,
        )
        statsDao.upsert(merged)

        activityLog.merge(ActivityHistory.decode(remote["activity"] as? String))

        val remoteFavorites = (remote["favorites"] as? List<*>).orEmpty().filterIsInstance<String>()
        for (chunk in remoteFavorites.chunked(400)) vocabDao.markFavoriteWords(chunk)
        val favorites = (vocabDao.getFavorites().map { it.word } + remoteFavorites).distinct().take(MAX_FAVORITES)

        val data = HashMap<String, Any>()
        data["uid"] = uid
        data["cardsPlayed"] = cards
        data["correctAnswers"] = correct
        data["practiceTimeSeconds"] = merged.practiceTimeSeconds
        data["perfectPronunciations"] = merged.perfectPronunciations.toLong()
        data["streakCount"] = streak
        data["activity"] = ActivityHistory.encode(activityLog.history())
        data["favorites"] = favorites
        if (lastDate != null) data["lastPracticeDate"] = lastDate

        withTimeoutOrNull(TIMEOUT_MS) { ref.set(data).await() } ?: throw IOException("No answer from the server")
    }

    private companion object {
        const val KEY_LAST = "last"
        const val KEY_UID = "uid"
        const val MIN_INTERVAL_MS = 5 * 60 * 1000L
        const val TIMEOUT_MS = 20_000L
        const val MAX_FAVORITES = 3000
    }
}
