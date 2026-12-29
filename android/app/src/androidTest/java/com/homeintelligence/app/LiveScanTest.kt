package com.homeintelligence.app

import android.Manifest
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.test.espresso.IdlingPolicies
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.homeintelligence.app.live.ActiveScan
import com.homeintelligence.app.live.LiveSources
import com.homeintelligence.app.live.ScanStore
import com.homeintelligence.live.Json
import com.homeintelligence.live.ProjectIO
import com.homeintelligence.live.Walker
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Escaneo en vivo de punta a punta en el emulador: nueva habitación -> escáner (la geometría aparece mientras llegan
 * los cuadros) -> finalizar -> resumen -> EXPLORE con joystick -> guardar, cerrar y volver a abrir.
 * El emulador no tiene profundidad real ni se mueve, así que los cuadros vienen de una grabación con pose y profundidad
 * (ReplaySource). Todo lo demás (motor, pantallas, guardado, recorrido) es el código de la app. Sin red.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LiveScanTest {
    @get:Rule(order = 0) val perm: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instr)
    private val shots = File(instr.targetContext.getExternalFilesDir(null), "screens").apply { mkdirs() }
    private val report = ArrayList<String>()

    init {
        IdlingPolicies.setMasterPolicyTimeout(3, TimeUnit.MINUTES)
        IdlingPolicies.setIdlingResourceTimeout(3, TimeUnit.MINUTES)
    }

    private fun dismiss() { repeat(2) { (device.findObject(By.text("Wait")) ?: device.findObject(By.text("Esperar")))?.click() } }
    private fun shot(name: String) { dismiss(); Thread.sleep(800); device.takeScreenshot(File(shots, "$name.png")); Log.i("LIVE", "captura $name") }
    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)
    private fun waitTag(t: String, ms: Long = 60_000) = rule.waitUntilAtLeastOneExists(hasTestTag(t), ms)
    private fun log(s: String) { report += s; Log.i("LIVE", s) }

    @Test
    fun liveScanExploreAndReopen() {
        val ctx = instr.targetContext
        val source = ReplaySource(instr.context)   // los cuadros están en el APK de prueba
        LiveSources.testSource = source
        try {
            ScanStore.root(ctx).deleteRecursively()
            shot("L01_inicio")
            waitTag("live_new"); tag("live_new").performClick()
            waitTag("live_name"); tag("live_name").performTextReplacement("Living de prueba")
            shot("L02_nueva_habitacion")
            tag("live_open_scanner").performClick()
            waitTag("live_gl", 90_000)
            // la geometría aparece mientras llegan los cuadros
            val t0 = System.currentTimeMillis()
            var k = 0
            while (!source.done && System.currentTimeMillis() - t0 < 8 * 60_000) {
                Thread.sleep(12_000)
                val st = ActiveScan.controller?.state?.value?.stats
                log("vivo ${(System.currentTimeMillis() - t0) / 1000} s: cuadros enviados ${source.sent}, " +
                    "paredes ${st?.wallsMeasured}/${st?.walls}, piso ${st?.floor}, techo ${st?.ceiling}, objetos ${st?.objects}, triángulos ${st?.triangles}")
                if (k < 4) shot("L03_vivo_${k + 1}")
                if (k == 2) { tag("live_toggle_3d").performClick(); Thread.sleep(1500); shot("L04_vivo_3d_grande"); tag("live_toggle_3d").performClick() }
                k++
            }
            Thread.sleep(4000)
            val st = ActiveScan.controller!!.state.value.stats!!
            assertTrue("se esperaban paredes", st.walls >= 3)
            assertTrue("se esperaba el piso", st.floor)
            shot("L05_vivo_final")
            tag("live_finish").performClick()
            Thread.sleep(1500); shot("L06_finalizando")
            waitTag("complete_summary", 4 * 60_000)
            shot("L07_resumen")
            val scan = ScanStore.list(ctx).first()
            log("guardado: " + scan.dir.listFiles()!!.joinToString { "${it.name} ${it.length() / 1024} KB" })
            assertTrue(File(scan.dir, "escena_juego.glb").length() > 10_000)
            // EXPLORE
            tag("complete_explore").performClick()
            waitTag("explore_gl", 60_000); Thread.sleep(3000)
            shot("L08_explore_primera_persona")
            tag("explore_joystick").performTouchInput { swipe(center, center + Offset(0f, -110f), 2500) }
            Thread.sleep(500)
            tag("explore_joystick").performTouchInput { swipe(center, center + Offset(100f, -60f), 2500) }
            shot("L09_explore_caminando")
            tag("explore_mode_ORBIT").performClick(); Thread.sleep(3000); shot("L10_explore_orbital")
            tag("explore_mode_ORBIT").assertIsSelected()   // el estado de la interfaz sigue al modo elegido
            tag("explore_mode_TOP").performClick(); Thread.sleep(3000); shot("L11_explore_superior")
            tag("explore_mode_ARCH").performClick(); Thread.sleep(3000); shot("L12_explore_arquitectonica")
            // colisiones con la escena guardada: caminar en círculos no atraviesa paredes
            val loaded = ProjectIO.readScene(File(scan.dir, "scene.bin"))
            val w = Walker(loaded.obstacles)
            var x = loaded.walkable.positions.getOrElse(0) { 0f }; var z = loaded.walkable.positions.getOrElse(2) { 0f }
            var crossings = 0
            repeat(300) { s ->
                val (nx, nz) = w.move(x, z, kotlin.math.cos(s * 0.41f) * 0.3f, kotlin.math.sin(s * 0.41f) * 0.3f)
                if (w.collides(nx, nz)) crossings++
                x = nx; z = nz
            }
            log("recorrido con colisiones: $crossings posiciones dentro de un obstáculo")
            assertTrue("el recorrido atravesó obstáculos", crossings == 0)
            // cerrar y volver a abrir: la reconstrucción sigue disponible
            rule.activityRule.scenario.recreate()
            Thread.sleep(3000)
            shot("L13a_tras_recrear")
            // la navegación se conserva al recrear: se vuelve al inicio con el botón Atrás
            repeat(6) {
                if (rule.onAllNodes(hasTestTag("live_list"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
                    device.pressBack(); Thread.sleep(1500)
                }
            }
            waitTag("live_list"); tag("live_list").performClick()
            waitTag("scan_Living de prueba", 30_000)
            shot("L13_mis_reconstrucciones")
            tag("scan_Living de prueba").performClick()
            waitTag("complete_explore", 30_000); tag("complete_explore").performClick()
            waitTag("explore_gl", 60_000); Thread.sleep(3000)
            shot("L14_reabierta")
            @Suppress("UNCHECKED_CAST")
            val arch = Json.parse(File(scan.dir, "architecture.json").readText()) as Map<String, Any?>
            log("arquitectura: paredes ${(arch["walls"] as List<*>).size}, aberturas ${(arch["openings"] as List<*>).size}, área ${arch["area_m2"]}")
            log("objetos: " + File(scan.dir, "objects.json").readText().take(600))
        } finally {
            LiveSources.testSource = null
            File(shots, "live_report.txt").writeText(report.joinToString("\n"))
        }
    }
}
