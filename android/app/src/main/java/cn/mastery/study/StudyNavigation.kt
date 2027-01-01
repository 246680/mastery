package cn.mastery.study

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigation.*
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

internal enum class Screen {
    Goals, Tasks, Review, Profile, Course, Chat, Ask, Practice, Words, Home, Question, Result,
    Cards, Advisor, English, Campus, Memory, Due, Library, Upload, Quiz, Maps, Week
}

internal val roots = setOf(Screen.Goals, Screen.Tasks, Screen.Review, Screen.Profile)

internal fun NavHostController.open(page: Screen, goal: String = "", replace: Boolean = false) {
    if (page in roots) {
        navigate(page.name) {
            popUpTo(Screen.Goals.name) { saveState = currentDestination?.route in roots.map { it.name } }
            launchSingleTop = true
            restoreState = true
        }
    } else {
        val active = currentDestination?.id
        navigate(page.name + "/" + goal) {
            if (replace && active != null) popUpTo(active) { inclusive = true }
            launchSingleTop = true
        }
    }
}

@Composable
internal fun StudyNavigation(
    render: @Composable (NavHostController, NavBackStackEntry, Screen, String) -> Unit
) {
    val nav = rememberNavController()
    val content by rememberUpdatedState(render)
    val current by nav.currentBackStackEntryAsState()
    val activeTab = roots.firstOrNull { it.name == (current?.destination?.route ?: Screen.Goals.name) }
    Column(Modifier.fillMaxSize().systemBarsPadding().displayCutoutPadding()) {
        NavHost(nav, startDestination = Screen.Goals.name, modifier = Modifier.weight(1f).fillMaxWidth(),
            enterTransition = { fadeIn(tween(160)) + slideInHorizontally(tween(180)) { it / 12 } },
            exitTransition = { fadeOut(tween(120)) },
            popEnterTransition = { fadeIn(tween(160)) },
            popExitTransition = { fadeOut(tween(120)) + slideOutHorizontally(tween(160)) { it / 12 } }
        ) {
            for (page in Screen.entries) {
                val path = if (page in roots) page.name else page.name + "/{goal}"
                composable(path) { entry ->
                    content(nav, entry, page, entry.arguments?.getString("goal").orEmpty())
                }
            }
        }
        if (activeTab != null) Tabs(activeTab) { target ->
            if (target != activeTab && nav.currentBackStackEntry == current) nav.open(target)
        }
    }
}
