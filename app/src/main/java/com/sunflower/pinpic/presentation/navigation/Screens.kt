package com.sunflower.pinpic.presentation.navigation

/**
 * Typed route objects for every top-level destination.
 *
 * Rules:
 * - Each object is an immutable singleton (no params yet; add data class entries when screens
 *   need arguments, e.g. `data class PlaceDetail(val id: String) : Screen()`).
 * - NavDisplay back-stack stores instances of these sealed-class entries.
 */
sealed class Screen {
    /** Shown immediately on launch; handles routing decision. */
    data object Splash : Screen()

    /** Auth gate — shown when the user is not signed in. */
    data object Login : Screen()

    /**
     * Main app shell with the bottom navigation bar.
     * Nested nav (Map / Gallery / Events / Search / Profile) lives inside this destination.
     */
    data object Main : Screen()
    data object SignUp: Screen()
    data object UsernameSetup: Screen()
    data class VerifyEmail(val email: String = "") : Screen()
    data class ForgotPassword(val email: String = "") : Screen()

    data object EditProfile : Screen()
    data object Settings : Screen()
    data class OtherUserProfile(
        val userId: String,
        val username: String = "",
        val name: String? = null,
        val pictureUrl: String? = null,
        val followerCount: Int = 0,
        val followingCount: Int = 0,
        val isFollowing: Boolean = false
    ) : Screen()
    data class OtherUserMap(
        val userId: String,
        val username: String = "",
        val name: String? = null
    ) : Screen()
    data class Story(val collectionId: String) : Screen()
}
