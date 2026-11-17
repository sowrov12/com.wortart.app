package com.wortart.app

import com.wortart.app.data.sync.ProgressSync
import com.google.firebase.auth.FirebaseAuth
import com.wortart.app.data.icons.IconStore
import com.wortart.app.data.sheets.VocabSheetSync
import android.app.Application
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import com.wortart.app.data.auth.AuthRepository
import com.wortart.app.data.auth.FirebaseAuthRepository
import com.wortart.app.data.auth.UnconfiguredAuthRepository
import com.wortart.app.data.lessons.AssetLessonsRepository
import com.wortart.app.data.lessons.LessonsRepository
import com.wortart.app.data.local.LocalDataResetter
import com.wortart.app.data.local.WortArtDatabase
import com.wortart.app.data.membership.MembershipRepository
import com.wortart.app.data.remote.AdminRepository
import com.wortart.app.data.stats.PrefsActivityLog
import com.wortart.app.domain.stats.ActivityLog
import com.wortart.app.data.remote.FirestoreAdminRepository
import com.wortart.app.data.remote.FirestoreInvitationRepository
import com.wortart.app.data.remote.FirestoreUserRepository
import com.wortart.app.data.remote.InvitationRepository
import com.wortart.app.data.remote.UnconfiguredAdminRepository
import com.wortart.app.data.remote.UnconfiguredInvitationRepository
import com.wortart.app.data.remote.UnconfiguredUserRepository
import com.wortart.app.data.remote.UserRepository
import com.wortart.app.data.local.seed.VocabSeeder
import com.wortart.app.data.repository.StatsRepository
import com.wortart.app.data.repository.StatsRepositoryImpl
import com.wortart.app.data.repository.VocabRepository
import com.wortart.app.data.repository.VocabRepositoryImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Registered in AndroidManifest.xml via android:name=".WortArtApp".
 *
 * Seeding runs in the background. Room Flows re-emit when the rows are inserted,
 * so screens that observe the repository update automatically on first launch.
 */
class WortArtApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: WortArtDatabase by lazy { WortArtDatabase.getInstance(this) }

    val vocabRepository: VocabRepository by lazy { VocabRepositoryImpl(database.vocabDao()) }

    val activityLog: ActivityLog by lazy { PrefsActivityLog(this) }

    val statsRepository: StatsRepository by lazy { StatsRepositoryImpl(database.userStatsDao(), activityLog) }

    /** False until app/google-services.json is added (see docs/FIREBASE_SETUP.md). */
    val firebaseConfigured: Boolean by lazy { FirebaseApp.getApps(this).isNotEmpty() }

    val authRepository: AuthRepository by lazy {
        if (firebaseConfigured) FirebaseAuthRepository(this) else UnconfiguredAuthRepository
    }

    val userRepository: UserRepository by lazy {
        if (firebaseConfigured) {
            FirestoreUserRepository(FirebaseFirestore.getInstance())
        } else {
            UnconfiguredUserRepository
        }
    }

    val invitationRepository: InvitationRepository by lazy {
        if (firebaseConfigured) {
            FirestoreInvitationRepository(FirebaseFirestore.getInstance())
        } else {
            UnconfiguredInvitationRepository
        }
    }

    val adminRepository: AdminRepository by lazy {
        if (firebaseConfigured) {
            FirestoreAdminRepository(FirebaseFirestore.getInstance())
        } else {
            UnconfiguredAdminRepository
        }
    }

    val lessonsRepository: LessonsRepository by lazy { AssetLessonsRepository(this) }

    val membershipRepository: MembershipRepository by lazy {
        MembershipRepository(authRepository, userRepository, appScope)
    }

    /** Clears favorites and statistics on this device and reloads the bundled words. */
    val localDataResetter: LocalDataResetter by lazy {
        LocalDataResetter(
            database,
            reseed = {
                vocabSync.forget()
                VocabSeeder(this, database).seedIfNeeded()
            },
            clearLocalState = { activityLog.clear() },
        )
    }

    /** The icons from the icon sheet; the saved ones are read here, at the first access. */
    val iconStore: IconStore by lazy { IconStore(this).also { it.loadSavedNow() } }

    private val progressSync: ProgressSync by lazy {
        ProgressSync(
            statsDao = database.userStatsDao(),
            vocabDao = database.vocabDao(),
            activityLog = activityLog,
            firestore = { FirebaseFirestore.getInstance() },
            currentUid = { if (firebaseConfigured) FirebaseAuth.getInstance().currentUser?.uid else null },
            context = this,
        )
    }

    /** Saves the progress to the account (and merges a copy from another phone) when online. */
    fun syncProgress(force: Boolean = false) {
        appScope.launch { progressSync.sync(force) }
    }

    private val vocabSync: VocabSheetSync by lazy { VocabSheetSync(this, database) }

    /** What the last check of the word sheets found, for the profile page. */
    val vocabSyncStatus: MutableStateFlow<String> by lazy { MutableStateFlow(vocabSync.lastStatus()) }

    /** Checks the word sheets in the background. Without [force] a recent check is not repeated. */
    fun syncVocabulary(force: Boolean) {
        appScope.launch {
            if (force) vocabSyncStatus.value = "Checking the sheets…"
            vocabSyncStatus.value = vocabSync.sync(force).message
        }
    }

    override fun onCreate() {
        super.onCreate()
        // At start and after every sign-in the progress is merged with the copy in the account.
        if (firebaseConfigured) {
            FirebaseAuth.getInstance().addAuthStateListener { auth ->
                if (auth.currentUser != null) syncProgress(force = true)
            }
        }
        appScope.launch {
            VocabSeeder(this@WortArtApp, database).seedIfNeeded()
            // Then follow the sheets, so a change in the sheets reaches the app.
            vocabSyncStatus.value = vocabSync.sync(false).message
        }
    }
}
