package com.homeintelligence.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.homeintelligence.app.ui.screens.CaptureScreen
import com.homeintelligence.app.ui.screens.HomeScreen
import com.homeintelligence.app.ui.screens.HouseScreen
import com.homeintelligence.app.ui.screens.ProcessScreen
import com.homeintelligence.app.ui.screens.ResultsScreen
import com.homeintelligence.app.ui.screens.ReviewScreen
import com.homeintelligence.app.ui.screens.RoomEditScreen
import com.homeintelligence.app.ui.screens.SettingsScreen
import com.homeintelligence.app.ui.theme.HiColors
import com.homeintelligence.app.ui.theme.HomeIntelligenceTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HomeIntelligenceTheme {
                Box(Modifier.fillMaxSize().background(HiColors.Background)) {
                    AppNav(vm)
                }
            }
        }
    }
}

object Routes {
    const val HOME = "home"
    const val SETTINGS = "settings"
    fun house(h: String) = "house/$h"
    fun roomEdit(h: String, r: String = "new") = "room/$h/$r"
    fun capture(h: String, r: String) = "capture/$h/$r"
    fun review(h: String, r: String) = "review/$h/$r"
    fun process(h: String, r: String) = "process/$h/$r"
    fun results(h: String, r: String) = "results/$h/$r"
}

@androidx.compose.runtime.Composable
fun AppNav(vm: AppViewModel) {
    val nav = rememberNavController()
    val back: () -> Unit = { nav.popBackStack() }
    val hr = listOf(navArgument("h") { type = NavType.StringType }, navArgument("r") { type = NavType.StringType })
    NavHost(nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(vm,
                onOpenHouse = { nav.navigate(Routes.house(it)) },
                onSettings = { nav.navigate(Routes.SETTINGS) })
        }
        composable(Routes.SETTINGS) { SettingsScreen(vm, onBack = back) }
        composable("house/{h}", listOf(navArgument("h") { type = NavType.StringType })) { e ->
            val h = e.arguments!!.getString("h")!!
            HouseScreen(vm, h, onBack = back,
                onAddRoom = { nav.navigate(Routes.roomEdit(h)) },
                onEditRoom = { r -> nav.navigate(Routes.roomEdit(h, r)) },
                onCapture = { r -> nav.navigate(Routes.capture(h, r)) },
                onReview = { r -> nav.navigate(Routes.review(h, r)) },
                onProcess = { r -> nav.navigate(Routes.process(h, r)) },
                onResults = { r -> nav.navigate(Routes.results(h, r)) },
                onSettings = { nav.navigate(Routes.SETTINGS) })
        }
        composable("room/{h}/{r}", hr) { e ->
            val h = e.arguments!!.getString("h")!!
            RoomEditScreen(vm, h, e.arguments!!.getString("r")!!, onBack = back,
                onSavedNew = { r -> nav.popBackStack(); nav.navigate(Routes.capture(h, r)) })
        }
        composable("capture/{h}/{r}", hr) { e ->
            val h = e.arguments!!.getString("h")!!; val r = e.arguments!!.getString("r")!!
            CaptureScreen(vm, h, r, onBack = back, onReview = { nav.popBackStack(); nav.navigate(Routes.review(h, r)) })
        }
        composable("review/{h}/{r}", hr) { e ->
            val h = e.arguments!!.getString("h")!!; val r = e.arguments!!.getString("r")!!
            ReviewScreen(vm, h, r, onBack = back,
                onCapture = { nav.navigate(Routes.capture(h, r)) },
                onProcess = { nav.popBackStack(); nav.navigate(Routes.process(h, r)) })
        }
        composable("process/{h}/{r}", hr) { e ->
            val h = e.arguments!!.getString("h")!!; val r = e.arguments!!.getString("r")!!
            ProcessScreen(vm, h, r, onBack = back, onResults = { nav.popBackStack(); nav.navigate(Routes.results(h, r)) },
                onSettings = { nav.navigate(Routes.SETTINGS) })
        }
        composable("results/{h}/{r}", hr) { e ->
            val h = e.arguments!!.getString("h")!!; val r = e.arguments!!.getString("r")!!
            ResultsScreen(vm, h, r, onBack = back, onReprocess = { nav.navigate(Routes.process(h, r)) })
        }
    }
}
