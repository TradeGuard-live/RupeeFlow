package com.naman.rupeeflow.data.shared

import android.app.Activity
import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.firebase.auth.*
import com.google.firebase.firestore.*
import com.naman.rupeeflow.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

data class SharedAccount(val uid: String, val email: String?, val isEmailVerified: Boolean)
private fun FirebaseUser.session() = SharedAccount(uid, email, isEmailVerified)

/** Lazily created only when the user opens shared groups. Gmail authorization is independent. */
class SharedFirebase private constructor(val app: FirebaseApp) {
    val auth = FirebaseAuth.getInstance(app)
    val firestore = FirebaseFirestore.getInstance(app)
    private val _user = MutableStateFlow(auth.currentUser?.session())
    val user = _user.asStateFlow()
    init {
        firestore.firestoreSettings = FirebaseFirestoreSettings.Builder()
            .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
        if (BuildConfig.DEBUG && BuildConfig.FIREBASE_EMULATOR_HOST.isNotBlank()) {
            auth.useEmulator(BuildConfig.FIREBASE_EMULATOR_HOST, 9099)
            firestore.useEmulator(BuildConfig.FIREBASE_EMULATOR_HOST, 8080)
        }
        auth.addAuthStateListener { _user.value = it.currentUser?.session() }
    }
    fun requireUid(): String = auth.currentUser?.takeIf { it.isEmailVerified }?.uid ?: error("Sign in and verify your email first")
    suspend fun signIn(email: String, password: String) { auth.signInWithEmailAndPassword(email.trim(), password).await() }
    suspend fun register(email: String, password: String) {
        auth.createUserWithEmailAndPassword(email.trim(), password).await().user!!.sendEmailVerification().await()
    }
    suspend fun refreshVerification() {
        auth.currentUser?.reload()?.await()
        auth.currentUser?.getIdToken(true)?.await()
        _user.value = auth.currentUser?.session()
    }
    suspend fun verifyEmail() { auth.currentUser?.sendEmailVerification()?.await() }
    suspend fun resetPassword(email: String) { auth.sendPasswordResetEmail(email.trim()).await() }
    suspend fun linkEmail(email: String, password: String) {
        requireNotNull(auth.currentUser).linkWithCredential(EmailAuthProvider.getCredential(email.trim(), password)).await()
    }
    suspend fun google(activity: Activity, link: Boolean = false) {
        check(BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) { "Google sign-in is not configured" }
        val response = CredentialManager.create(activity).getCredential(activity,
            GetCredentialRequest.Builder().addCredentialOption(GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()).build())
        val credential = GoogleAuthProvider.getCredential(GoogleIdTokenCredential.createFrom(response.credential.data).idToken, null)
        if (link) requireNotNull(auth.currentUser).linkWithCredential(credential).await() else auth.signInWithCredential(credential).await()
    }
    suspend fun apple(activity: Activity, link: Boolean = false) {
        val provider = OAuthProvider.newBuilder("apple.com", auth).setScopes(listOf("email", "name")).build()
        if (link) requireNotNull(auth.currentUser).startActivityForLinkWithProvider(activity, provider).await()
        else (auth.pendingAuthResult ?: auth.startActivityForSignInWithProvider(activity, provider)).await()
    }
    fun signOut() { auth.signOut(); _user.value = null }
    // Requires recent login. The UI must first transfer leadership and revoke all memberships.
    suspend fun deleteAccount(activity: Activity) {
        val uid = requireUid()
        check(firestore.collection("memberships/$uid/groups").whereEqualTo("active", true).get(Source.SERVER).await().isEmpty) {
            "Leave all shared groups or ask their leader to remove you before deleting your account"
        }
        val account = requireNotNull(auth.currentUser)
        if (account.providerData.any { it.providerId == "apple.com" }) {
            val result = account.startActivityForReauthenticateWithProvider(activity, OAuthProvider.newBuilder("apple.com", auth).build()).await()
            val accessToken = (result.credential as? OAuthCredential)?.accessToken ?: error("Apple authorization did not return a revocation token")
            auth.revokeAccessToken(accessToken).await()
        }
        firestore.document("users/$uid").delete().await()
        requireNotNull(auth.currentUser).delete().await()
        _user.value = null
    }
    companion object {
        @Volatile private var instance: SharedFirebase? = null
        fun configured() = BuildConfig.FIREBASE_API_KEY.isNotBlank() && BuildConfig.FIREBASE_APP_ID.isNotBlank() && BuildConfig.FIREBASE_PROJECT_ID.isNotBlank()
        fun get(context: Context): SharedFirebase {
            check(configured()) { "Cloud sharing is not configured. Offline groups remain available." }
            return instance ?: synchronized(this) {
                instance ?: run {
                    val app = FirebaseApp.initializeApp(context.applicationContext, FirebaseOptions.Builder()
                        .setApiKey(BuildConfig.FIREBASE_API_KEY).setApplicationId(BuildConfig.FIREBASE_APP_ID)
                        .setProjectId(BuildConfig.FIREBASE_PROJECT_ID).build(), "shared-groups")
                    FirebaseAppCheck.getInstance(app).installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance())
                    SharedFirebase(app).also { instance = it }
                }
            }
        }
    }
}
