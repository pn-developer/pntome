package dev.pntome.app.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.serialization.Serializable

/**
 * Type-safe routes (Navigation-Compose, Kotlin serialization based routes). See design.md §6.
 */
sealed interface Route {
    /** Settings tab: a nested graph of [SettingsHome] and the [Document] pages it opens. */
    @Serializable
    data object Settings : Route

    /** Settings home: watch pairing plus the About / License / Help buttons. */
    @Serializable
    data object SettingsHome : Route

    /** A read-only document; [doc] is an [dev.pntome.app.ui.settings.AppDocument] name. */
    @Serializable
    data class Document(val doc: String) : Route

    @Serializable
    data object Folders : Route

    @Serializable
    data object Sync : Route

    /** Player tab: queue management, now-playing graphics and transport controls. */
    @Serializable
    data object Player : Route
}

/**
 * Describes a bottom-navigation entry: its route, label, and icon.
 */
data class TopLevelDestination(
    val route: Route,
    val label: String,
    val icon: ImageVector,
)

/** The four top-level destinations rendered in the bottom navigation bar, in bar order. */
val topLevelDestinations: List<TopLevelDestination> = listOf(
    TopLevelDestination(Route.Settings, "Settings", Icons.Filled.Settings),
    TopLevelDestination(Route.Folders, "Folders", Icons.AutoMirrored.Filled.List),
    TopLevelDestination(Route.Sync, "Sync", Icons.Filled.Refresh),
    TopLevelDestination(Route.Player, "Player", Icons.Filled.PlayArrow),
)
