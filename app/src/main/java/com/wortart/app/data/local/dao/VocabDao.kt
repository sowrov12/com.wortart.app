package com.wortart.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.wortart.app.data.local.entity.VocabEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data access for [VocabEntity].
 *
 * Declared as an abstract class (not an interface) so it can hold the
 * [upsertPreservingFavorites] transaction.
 *
 * Filter parameters are optional: pass null to skip that filter.
 */
@Dao
abstract class VocabDao {

    // ---- Writes ----

    /** Inserts new words and ignores ids that already exist. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertAll(items: List<VocabEntity>)

    @Upsert
    abstract suspend fun upsertAll(items: List<VocabEntity>)

    @Query("SELECT id FROM vocab_table WHERE isFavorite = 1")
    abstract suspend fun getFavoriteIds(): List<String>

    /**
     * Inserts or updates words from a new dataset without losing the user's favorites.
     */
    @Transaction
    open suspend fun upsertPreservingFavorites(items: List<VocabEntity>) {
        val favoriteIds = getFavoriteIds().toSet()
        upsertAll(items.map { it.copy(isFavorite = it.id in favoriteIds) })
    }

    @Query("DELETE FROM vocab_table")
    abstract suspend fun deleteAll()

    @Query("SELECT * FROM vocab_table WHERE category IN (:categories)")
    abstract suspend fun getByCategories(categories: List<String>): List<VocabEntity>

    @Query("UPDATE vocab_table SET isFavorite = 1 WHERE word IN (:words)")
    abstract suspend fun markFavoriteWords(words: List<String>)

    @Query("SELECT * FROM vocab_table WHERE isFavorite = 1")
    abstract suspend fun getFavorites(): List<VocabEntity>

    /** Replaces every word with [items] in one step. */
    @Transaction
    open suspend fun replaceAll(items: List<VocabEntity>) {
        deleteAll()
        upsertAll(items)
    }

    /** Replaces the whole dataset (old words that are no longer shipped disappear) and keeps favorites. */
    @Transaction
    open suspend fun replaceAllPreservingFavorites(items: List<VocabEntity>) {
        val favorites = getFavorites()
        val favoriteIds = favorites.map { it.id }.toSet()
        val favoriteWords = favorites.map { it.word }.toSet()
        deleteAll()
        upsertAll(items.map { it.copy(isFavorite = it.id in favoriteIds || it.word in favoriteWords) })
    }

    @Query("UPDATE vocab_table SET isFavorite = :isFavorite WHERE id = :id")
    abstract suspend fun setFavorite(id: String, isFavorite: Boolean)

    // ---- Reads ----

    @Query("SELECT COUNT(*) FROM vocab_table")
    abstract suspend fun count(): Int

    @Query("SELECT * FROM vocab_table WHERE id = :id")
    abstract suspend fun getById(id: String): VocabEntity?

    @Query("SELECT * FROM vocab_table ORDER BY word COLLATE NOCASE")
    abstract fun observeAll(): Flow<List<VocabEntity>>

    @Query(
        """
        SELECT * FROM vocab_table
        WHERE (:level IS NULL OR level = :level)
          AND (:category IS NULL OR category = :category)
          AND (:topic IS NULL OR topic = :topic OR tags LIKE '%,' || :topic || ',%')
          AND (:favoritesOnly = 0 OR isFavorite = 1)
        ORDER BY word COLLATE NOCASE
        """
    )
    abstract fun observeFiltered(
        level: String? = null,
        category: String? = null,
        topic: String? = null,
        favoritesOnly: Boolean = false,
    ): Flow<List<VocabEntity>>

    /**
     * Searches German, English and Bengali text.
     * [query] must already be passed through [escapeForLike].
     * Note: SQLite's LIKE is case-insensitive for ASCII only (not ä/ö/ü).
     */
    @Query(
        """
        SELECT * FROM vocab_table
        WHERE (word LIKE '%' || :query || '%' ESCAPE '\'
               OR translationEn LIKE '%' || :query || '%' ESCAPE '\'
               OR (:includeBengali = 1 AND translationBn LIKE '%' || :query || '%' ESCAPE '\'))
          AND (:level IS NULL OR level = :level)
          AND (:category IS NULL OR category = :category)
          AND (:topic IS NULL OR topic = :topic OR tags LIKE '%,' || :topic || ',%')
          AND (:favoritesOnly = 0 OR isFavorite = 1)
        ORDER BY word COLLATE NOCASE
        """
    )
    abstract fun search(
        query: String,
        level: String? = null,
        category: String? = null,
        topic: String? = null,
        favoritesOnly: Boolean = false,
        includeBengali: Boolean = true,
    ): Flow<List<VocabEntity>>

    @Query("SELECT * FROM vocab_table WHERE isFavorite = 1 ORDER BY word COLLATE NOCASE")
    abstract fun observeFavorites(): Flow<List<VocabEntity>>

    /** The distinct tag lists of all words, used to find every group for the Explore grid. */
    @Query("SELECT DISTINCT tags FROM vocab_table WHERE tags IS NOT NULL")
    abstract fun observeTagSets(): Flow<List<String>>

    /** Distinct topics for the Explore category grid. */
    @Query("SELECT DISTINCT topic FROM vocab_table ORDER BY topic COLLATE NOCASE")
    abstract fun observeTopics(): Flow<List<String>>

    /**
     * Random words of the same category and level, used as wrong answer options
     * for meaning / antonym / comparative questions.
     */
    @Query(
        """
        SELECT * FROM vocab_table
        WHERE category = :category AND level = :level AND id != :excludeId
        ORDER BY RANDOM()
        LIMIT :limit
        """
    )
    abstract suspend fun getRandomDistractors(
        category: String,
        level: String,
        excludeId: String,
        limit: Int,
    ): List<VocabEntity>
}

/** Escapes `%`, `_` and `\` so user input is matched literally by [VocabDao.search]. */
fun String.escapeForLike(): String =
    replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
