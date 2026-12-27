package com.jorge.koreandiary.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.desktop.ui.FeatureFlowCard
import com.jorge.koreandiary.desktop.ui.FeaturesView
import com.jorge.koreandiary.desktop.ui.KoreanDiaryTheme
import com.jorge.koreandiary.features.Features
import com.jorge.koreandiary.features.Platform
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * El diagrama de «Workbook en un chat» («?» › «Cómo se usa»), con los textos de verdad. Es el mismo dibujo en el
 * celular y en la PC, así que aquí también se mira al ancho de un celular. Deja capturas en build/screens.
 */
@OptIn(ExperimentalTestApi::class)
class FlowDiagramTest {

    private val flow = Features.flows.first { it.title == "Workbook en un chat" }

    private fun ComposeUiTest.screenshot(name: String) {
        val dir = File(System.getProperty("koreandiary.screens") ?: "build/screens").apply { mkdirs() }
        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
    }

    /** Un celular angosto (360 dp), en claro y oscuro, y con la letra grande de Android. */
    @Test
    fun alAnchoDeUnCelular() {
        for ((name, dark, font) in listOf(Triple("claro", false, 1f), Triple("oscuro", true, 1f), Triple("letra-grande", false, 1.5f))) {
            val height = if (font > 1f) 7000 else 3600
            runDesktopComposeUiTest(width = 720, height = height) {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(2f, font)) {
                        KoreanDiaryTheme(dark = dark) {
                            Box(Modifier.width(360.dp).background(MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp)) {
                                FeatureFlowCard(flow, Platform.PHONE, Modifier.testTag("recorrido"))
                            }
                        }
                    }
                }
                waitForIdle()
                screenshot("diagrama-celular-$name")
                for (step in flow.steps) onNodeWithText(step.text).assertIsDisplayed()
                // Lo que pegas en el chat queda al lado del botón que lo copia; lo que traes, debajo.
                fun top(i: Int) = onNodeWithText(flow.steps[i - 1].title).getUnclippedBoundsInRoot()
                assertTrue(top(3).left > top(2).right && top(8).left > top(7).right)
                assertTrue(top(9).top > top(8).bottom && top(9).right < top(8).left)
                val bottom = onNodeWithTag("recorrido").getUnclippedBoundsInRoot().bottom
                assertTrue("Entra entero en la captura", bottom < (height / 2).dp)
            }
        }
    }

    /** En la PC se llega desde el índice; Workbook está solo en el celular, así que sale en gris. */
    @Test
    fun enLaPcSeLlegaDesdeElIndice() = runDesktopComposeUiTest(width = 1100, height = 900) {
        setContent { KoreanDiaryTheme(dark = false) { FeaturesView(onBack = {}, Modifier.background(MaterialTheme.colorScheme.surface)) } }
        onNodeWithText("Cómo se usa").performClick()
        onNodeWithText(flow.title).performClick()
        waitForIdle()
        onNodeWithText(flow.where).assertIsDisplayed()
        onNodeWithText(flow.steps[0].title).assertIsDisplayed()
        screenshot("diagrama-pc")
    }
}
