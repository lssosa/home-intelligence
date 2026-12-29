package com.homeintelligence.app

import android.Manifest
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.espresso.IdlingPolicies
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Prueba de punta a punta en un dispositivo o emulador con el motor corriendo en la PC:
 * conexión -> vivienda -> habitación -> fotos con CameraX -> envío -> procesamiento -> resultados -> exportación.
 * Argumento: -e serverUrl 10.0.2.2:8765 (en el emulador, 10.0.2.2 es la PC anfitriona).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class EndToEndTest {
    @get:Rule(order = 0) val perm: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instr)
    private val shots = File(instr.targetContext.getExternalFilesDir(null), "screens").apply { mkdirs() }

    init {
        // El emulador de CI es lento: más margen para que la interfaz quede quieta.
        IdlingPolicies.setMasterPolicyTimeout(3, TimeUnit.MINUTES)
        IdlingPolicies.setIdlingResourceTimeout(3, TimeUnit.MINUTES)
    }

    /** Cierra avisos del sistema del emulador ("System UI isn't responding") que tapan la app. */
    private fun dismissSystemDialogs() {
        repeat(2) {
            val wait = device.findObject(By.text("Wait")) ?: device.findObject(By.text("Esperar"))
            wait?.click()
        }
    }

    private fun shot(name: String) {
        dismissSystemDialogs()
        rule.waitForIdle()
        Thread.sleep(600)
        dismissSystemDialogs()
        device.takeScreenshot(File(shots, "$name.png"))
        Log.i("E2E", "captura $name")
    }

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    private fun waitTag(t: String, ms: Long = 30_000) = rule.waitUntilAtLeastOneExists(hasTestTag(t), ms)

    @Test
    fun fullFlow() {
        val server = InstrumentationRegistry.getArguments().getString("serverUrl", "10.0.2.2:8765")
        val photos = InstrumentationRegistry.getArguments().getString("photos", "6").toInt()

        shot("01_inicio")
        tag("open_settings").performClick()
        tag("server_url").performTextReplacement(server)
        tag("test_connection").performClick()
        waitTag("connection_ok", 60_000)
        shot("02_conexion")
        tag("back").performClick()

        // En el emulador de CI pueden aparecer avisos del sistema que cierran el cuadro: se reintenta.
        var created = false
        for (attempt in 1..3) {
            dismissSystemDialogs()
            tag("new_house").performClick()
            waitTag("house_name")
            try {
                tag("house_name").performTextReplacement("Casa de prueba")
                tag("house_create").performClick()
                created = true
                break
            } catch (e: AssertionError) {
                Log.w("E2E", "reintento al crear la vivienda: ${e.message}")
            }
        }
        assertTrue("no se pudo crear la vivienda", created)
        waitTag("add_room")
        tag("add_room").performClick()
        tag("room_name").performTextReplacement("Living")
        tag("type_living").performClick()
        tag("dim_w").performTextReplacement("4")
        tag("dim_l").performTextReplacement("5")
        tag("dim_h").performTextReplacement("2,6")
        tag("add_door").performScrollTo().performClick()
        tag("opening_wall").performTextReplacement("Entrada")
        tag("opening_add").performClick()
        shot("03_habitacion")
        tag("save_room").performScrollTo().performClick()

        waitTag("shutter")
        Thread.sleep(4000) // la cámara del emulador tarda en entregar cuadros
        shot("04_captura")
        for (i in 1..photos) {
            tag("shutter").performClick()
            rule.waitUntil(30_000) {
                rule.onAllNodes(hasTestTag("keep_photo")).fetchSemanticsNodes().isNotEmpty() ||
                    rule.onAllNodes(hasText("$i de ~", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            if (rule.onAllNodes(hasTestTag("keep_photo")).fetchSemanticsNodes().isNotEmpty()) {
                if (i == 1) shot("05_aviso_calidad")
                tag("keep_photo").performClick()
            }
            Thread.sleep(1500)
        }
        shot("06_captura_con_fotos")
        tag("capture_done").performClick()
        waitTag("confirm_room")
        shot("07_revision")
        tag("confirm_room").performClick()
        waitTag("send_process")
        shot("08_procesamiento")
        tag("send_process").performClick()
        rule.waitUntil(20 * 60_000L) {
            rule.onAllNodes(hasTestTag("job_status_done")).fetchSemanticsNodes().isNotEmpty() ||
                rule.onAllNodes(hasTestTag("job_status_failed")).fetchSemanticsNodes().isNotEmpty() ||
                rule.onAllNodes(hasTestTag("retry")).fetchSemanticsNodes().isNotEmpty()
        }
        Thread.sleep(1500)
        shot("09_procesado")
        assertTrue("el procesamiento falló", rule.onAllNodes(hasTestTag("job_status_done")).fetchSemanticsNodes().isNotEmpty())
        waitTag("see_results", 60_000)
        tag("see_results").performScrollTo().performClick()
        waitTag("results_summary")
        shot("10_resultados_objetos")
        tag("tab_1").performClick(); Thread.sleep(3000); shot("11_resultados_fotos")
        tag("tab_2").performClick(); Thread.sleep(3000); shot("12_resultados_profundidad")
        tag("tab_3").performClick(); Thread.sleep(3000); shot("13_resultados_3d")
        tag("tab_4").performClick()
        tag("export_results").performClick()
        waitTag("export_message", 120_000)
        shot("14_exportacion")
        assertTrue(rule.onAllNodes(hasText("guardada", substring = true)).fetchSemanticsNodes().isNotEmpty())
    }
}
