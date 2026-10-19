package com.maastudio.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maastudio.app.ui.theme.MaaStudioTheme
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModelProvider

private val Cream = Color(0xFFFFF9F0)
private val Maroon = Color(0xFF641E32)
private val Ink = Color(0xFF34262B)
private val Muted = Color(0xFF716167)
private val Rose = Color(0xFFF3E4E3)

class MainActivity : ComponentActivity() {
    private val exportViewModel by lazy {
        ViewModelProvider(this, ExportViewModel.Factory(applicationContext))[ExportViewModel::class.java]
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CompositionLocalProvider(LocalExportViewModel provides exportViewModel) {
                MaaStudioTheme { MaaStudioScreen() }
            }
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations) exportViewModel.cancel(forBackground = true)
        super.onStop()
    }
}

@Composable
private fun MaaStudioScreen() {
    val selectionState = rememberSaveableStateHolder()
    val editingState = rememberSaveable(saver = ClipEditingState.StateSaver) { ClipEditingState() }
    var selectingVideos by rememberSaveable { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableStateOf("Home") }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val comingSoon: (String) -> Unit = { message ->
        scope.launch { snackbar.showSnackbar(message) }
    }
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Maroon, onPrimary = Color.White, background = Cream,
            surface = Cream, onSurface = Ink, onBackground = Ink,
            secondaryContainer = Rose, onSecondaryContainer = Maroon
        )
    ) {
        Scaffold(
            containerColor = Cream,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                NavigationBar(containerColor = Cream, tonalElevation = 0.dp) {
                    listOf("Home", "Projects", "Settings").forEachIndexed { index, title ->
                        NavigationBarItem(
                            selected = selectedTab == title,
                            onClick = { selectingVideos = false; selectedTab = title },
                            icon = { StudioIcon(index) },
                            label = { Text(title, fontWeight = FontWeight.Medium) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Maroon, selectedTextColor = Maroon,
                                indicatorColor = Rose, unselectedIconColor = Muted,
                                unselectedTextColor = Muted
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                if (selectingVideos) {
                    selectionState.SaveableStateProvider("video-selection") {
                        VideoSelectionFlow(editingState = editingState, onBack = { selectingVideos = false })
                    }
                } else Column(
                    Modifier.widthIn(max = 840.dp).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(28.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("MADE WITH LOVE", color = Maroon, fontSize = 11.sp,
                            letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                        Text("Maa Studio", color = Maroon, fontFamily = FontFamily.Serif,
                            fontSize = 38.sp, fontWeight = FontWeight.Bold)
                        Text("Your memories, beautifully told.", color = Muted,
                            style = MaterialTheme.typography.bodyLarge)
                    }
                    when (selectedTab) {
                        "Home" -> {
                            Surface(shape = RoundedCornerShape(28.dp), color = Rose) {
                                Column(Modifier.fillMaxWidth().padding(24.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                    Text("Every memory deserves a story.", color = Maroon,
                                        fontFamily = FontFamily.Serif, fontSize = 27.sp,
                                        fontWeight = FontWeight.Medium)
                                    Text("Turn the moments you love into something beautiful.",
                                        color = Muted, style = MaterialTheme.typography.bodyLarge)
                                    Button(
                                        onClick = { selectingVideos = true },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                                        shape = RoundedCornerShape(16.dp),
                                        contentPadding = PaddingValues(16.dp)
                                    ) {
                                        Text("+", fontSize = 24.sp, modifier = Modifier.clearAndSetSemantics { })
                                        Spacer(Modifier.width(10.dp))
                                        Text("Create New Video", style = MaterialTheme.typography.titleMedium)
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                SectionTitle("A little inspiration")
                                Text("Start with a style that feels like you.", color = Muted)
                                BoxWithConstraints(Modifier.fillMaxWidth()) {
                                    if (maxWidth >= 560.dp) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                            TemplateCard(true, Modifier.weight(1f), comingSoon)
                                            TemplateCard(false, Modifier.weight(1f), comingSoon)
                                        }
                                    } else {
                                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                            TemplateCard(true, Modifier.fillMaxWidth(), comingSoon)
                                            TemplateCard(false, Modifier.fillMaxWidth(), comingSoon)
                                        }
                                    }
                                }
                            }
                            RecentProjects()
                        }
                        "Projects" -> RecentProjects()
                        else -> {
                            SectionTitle("Settings")
                            Text("Make yourself at home. More settings are coming soon.", color = Muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(title, color = Ink, fontSize = 23.sp, fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold)
}

@Composable
private fun TemplateCard(devotion: Boolean, modifier: Modifier, onClick: (String) -> Unit) {
    val title = if (devotion) "Bhakti & Devotion" else "Cinematic Performance"
    Card(
        onClick = { onClick("$title templates are coming soon.") },
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFDF9))
    ) {
        Box(
            Modifier.fillMaxWidth().height(124.dp).background(
                Brush.linearGradient(
                    if (devotion) listOf(Color(0xFFF2DDB7), Color(0xFFC88357))
                    else listOf(Color(0xFF873E53), Color(0xFF321E36))
                )
            ), contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.size(100.dp).clearAndSetSemantics { }) {
                val gold = Color(0xFFFFE9BF)
                if (devotion) {
                    drawCircle(gold.copy(alpha = .18f), radius = size.width * .48f)
                    drawCircle(gold.copy(alpha = .35f), radius = size.width * .34f)
                    val flame = Path().apply {
                        moveTo(center.x, size.height * .17f)
                        cubicTo(size.width * .85f, size.height * .64f, size.width * .3f,
                            size.height * .66f, center.x, size.height * .17f)
                    }
                    drawPath(flame, gold)
                    drawArc(gold, 0f, 180f, true, Offset(size.width * .18f, size.height * .58f),
                        Size(size.width * .64f, size.height * .3f))
                } else {
                    drawCircle(gold.copy(alpha = .12f), radius = size.width * .48f)
                    drawRoundRect(gold, Offset(size.width * .13f, size.height * .22f),
                        Size(size.width * .74f, size.height * .56f),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(12f), style = Stroke(3.dp.toPx()))
                    val play = Path().apply {
                        moveTo(size.width * .43f, size.height * .35f)
                        lineTo(size.width * .66f, center.y)
                        lineTo(size.width * .43f, size.height * .65f)
                        close()
                    }
                    drawPath(play, gold)
                }
            }
        }
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = Maroon, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Text(if (devotion) "For moments of faith and peace" else "Let your special moments shine",
                color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun RecentProjects() {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionTitle("Recent Projects")
        Surface(shape = RoundedCornerShape(22.dp), color = Color(0xFFF1EBE3)) {
            Column(Modifier.fillMaxWidth().padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StudioIcon(1, Modifier.size(32.dp))
                Text("A home for your memories", color = Ink,
                    style = MaterialTheme.typography.titleMedium)
                Text("Your creations will appear here.", color = Muted,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

// Decorative icons use Compose drawing primitives, keeping the existing dependencies.
@Composable
private fun StudioIcon(kind: Int, modifier: Modifier = Modifier.size(24.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier.clearAndSetSemantics { }) {
        val stroke = Stroke(width = 2.dp.toPx())
        val w = size.width
        val h = size.height
        when (kind) {
            0 -> {
                val home = Path().apply {
                    moveTo(w * .12f, h * .46f); lineTo(w * .5f, h * .13f)
                    lineTo(w * .88f, h * .46f); lineTo(w * .88f, h * .87f)
                    lineTo(w * .59f, h * .87f); lineTo(w * .59f, h * .6f)
                    lineTo(w * .4f, h * .6f); lineTo(w * .4f, h * .87f)
                    lineTo(w * .12f, h * .87f); close()
                }
                drawPath(home, color, style = stroke)
            }
            1 -> {
                val folder = Path().apply {
                    moveTo(w * .1f, h * .25f); lineTo(w * .4f, h * .25f)
                    lineTo(w * .5f, h * .36f); lineTo(w * .9f, h * .36f)
                    lineTo(w * .9f, h * .82f); lineTo(w * .1f, h * .82f); close()
                }
                drawPath(folder, color, style = stroke)
            }
            else -> {
                drawCircle(color, w * .3f, style = stroke)
                drawCircle(color, w * .1f, style = stroke)
                repeat(8) { index ->
                    val angle = index * Math.PI / 4
                    val direction = Offset(kotlin.math.cos(angle).toFloat(), kotlin.math.sin(angle).toFloat())
                    drawLine(color, center + direction * (w * .31f),
                        center + direction * (w * .43f), strokeWidth = 2.dp.toPx())
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 900)
@Composable
private fun MaaStudioPreview() {
    MaaStudioTheme { MaaStudioScreen() }
}
