package com.hawkyss.uniplayerplus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.hawkyss.uniplayerplus.ui.navigation.AppNavHost
import com.hawkyss.uniplayerplus.ui.theme.UniPlayerPlusTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            UniPlayerPlusTheme {
                AppNavHost()
            }
        }
    }
}
