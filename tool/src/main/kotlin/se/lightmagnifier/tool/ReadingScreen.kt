package se.lightmagnifier.tool

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.*
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal enum class ReaderSize(val label: String, val scale: Float) {
    Standard("Standard", 1f), Large("Stor", 1.2f), Larger("Större", 1.4f), ExtraLarge("Extra stor", 1.65f)
}

internal class ReaderSettings(private val store: DataStore<Preferences>) {
    private val key = stringPreferencesKey("magnifier_reader_text_size")
    val size = store.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }.map { prefs -> ReaderSize.entries.firstOrNull { it.name == prefs[key] } ?: ReaderSize.Standard }

    suspend fun set(value: ReaderSize) {
        store.edit { it[key] = value.name }
    }
}

internal class ReadingScreen(
    activity: SealedLightActivity,
    private val blocks: List<ReadingBlock>,
    private val settings: ReaderSettings,
) : SimpleLightScreen<Unit>(activity) {
    private val scroll = ScrollState(0)

    @Composable
    override fun Content() {
        val size by settings.size.collectAsState(initial = ReaderSize.Standard)
        ReaderPage(
            blocks, size, scroll,
            back = { goBack() },
            settings = { navigateTo({ ReaderSizeScreen(it, settings) }) },
        )
    }
}

@Composable
internal fun ReaderPage(
    blocks: List<ReadingBlock>,
    size: ReaderSize,
    scroll: ScrollState,
    back: () -> Unit,
    settings: () -> Unit,
) {
    val colors by LightThemeController.colors.collectAsState()
    val typography = rememberLightTypography()
    LightTheme(colors = colors, typography = typography) {
        Column(Modifier.fillMaxSize().background(colors.background)) {
            LightTopBar(
                leftButton = LightBarButton.LightIcon(LightIcons.BACK, back, "Tillbaka"),
                rightButton = LightBarButton.LightIcon(LightIcons.SETTINGS, settings, "Textstorlek"),
            )
            CompositionLocalProvider(LocalLightTypography provides typography.forReader(size)) {
                LightScrollView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    scrollBarPosition = LightScrollBarPosition.Inside,
                    scrollState = scroll,
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 12.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        blocks.forEach { block ->
                            when (block.kind) {
                                ReadingKind.Title -> LightText(block.lines.joinToString(" "), LightTextVariant.Title,
                                    modifier = Modifier.semantics { heading() })
                                ReadingKind.Heading -> LightText(block.lines.joinToString(" "), LightTextVariant.Heading,
                                    modifier = Modifier.padding(top = 6.dp).semantics { heading() })
                                ReadingKind.Paragraph -> LightText(block.lines.joinToString(" "), LightTextVariant.Copy)
                                ReadingKind.Caption -> LightText(block.lines.joinToString(" "), LightTextVariant.Detail, lighten = true)
                                ReadingKind.Table -> Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    block.lines.forEachIndexed { index, row ->
                                        if (index > 0) HorizontalDivider(color = colors.contentSecondary.copy(alpha = .35f))
                                        LightText(row, LightTextVariant.Copy)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal class ReaderSizeScreen(activity: SealedLightActivity, private val settings: ReaderSettings) :
    SimpleLightScreen<Unit>(activity) {
    @Composable
    override fun Content() {
        val size by settings.size.collectAsState(initial = ReaderSize.Standard)
        val colors by LightThemeController.colors.collectAsState()
        val typography = rememberLightTypography()
        val scope = rememberCoroutineScope()
        var failed by remember { mutableStateOf(false) }
        LightTheme(colors = colors, typography = typography) {
            Column(Modifier.fillMaxSize().background(colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, { goBack() }, "Tillbaka"),
                    center = LightTopBarCenter.Text("Textstorlek"),
                )
                LightScrollView(Modifier.weight(1f).padding(horizontal = 24.dp)) {
                    ReaderSize.entries.forEachIndexed { index, option ->
                        if (index > 0) HorizontalDivider(color = colors.contentSecondary.copy(alpha = .35f))
                        CompositionLocalProvider(LocalLightTypography provides typography.forReader(option)) {
                            val chosen = option == size
                            Column(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .semantics { selected = chosen }.lightClickable(role = Role.Button) {
                                        scope.launch {
                                            try {
                                                settings.set(option)
                                                failed = false
                                            } catch (_: IOException) {
                                                failed = true
                                            }
                                        }
                                    }.padding(vertical = 9.dp),
                            ) {
                                LightText(option.label, LightTextVariant.Copy)
                                if (chosen) LightText("Vald", LightTextVariant.Fine, lighten = true)
                            }
                        }
                    }
                    if (failed) LightText("Kunde inte spara textstorleken.", LightTextVariant.Detail)
                }
            }
        }
    }
}

private fun LightTypography.forReader(size: ReaderSize): LightTypography {
    fun TextStyle.scale() = copy(
        fontSize = if (fontSize == TextUnit.Unspecified) fontSize else fontSize * size.scale,
        lineHeight = if (lineHeight == TextUnit.Unspecified) lineHeight else lineHeight * size.scale,
    )
    val readerTitleSize = heading.fontSize * (1.14f * size.scale)
    return copy(
        title = heading.copy(fontSize = readerTitleSize, lineHeight = readerTitleSize * 1.18f,
            fontWeight = FontWeight.Medium),
        heading = heading.scale().copy(fontWeight = FontWeight.Medium),
        copy = copy.scale(), detail = detail.scale(), fine = fine.scale(),
    )
}
