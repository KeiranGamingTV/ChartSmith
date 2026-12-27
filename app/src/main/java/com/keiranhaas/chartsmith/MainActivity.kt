package com.keiranhaas.chartsmith

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

private val colors = darkColorScheme(
    primary = Color(0xFF4FC3F7),
    onPrimary = Color(0xFF00131C),
    background = Color(0xFF101214),
    surface = Color(0xFF16191D),
    onSurface = Color(0xFFE3E6EA),
    secondaryContainer = Color(0xFF234355),
    onSecondaryContainer = Color(0xFFD6F1FF)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            val shape = RoundedCornerShape(4.dp)
            MaterialTheme(colorScheme = colors, shapes = Shapes(shape, shape, shape, shape, shape)) {
                Surface(Modifier.fillMaxSize()) {
                    val vm: EditorViewModel = viewModel()
                    val context = LocalContext.current
                    LaunchedEffect(vm.message) {
                        vm.message?.let {
                            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
                            vm.message = null
                        }
                    }
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        if (vm.song == null) LibraryScreen(vm) else EditorScreen(vm)
                        if (vm.busy) {
                            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                vm.progress?.let { Text(it, Modifier.padding(top = 12.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }
}