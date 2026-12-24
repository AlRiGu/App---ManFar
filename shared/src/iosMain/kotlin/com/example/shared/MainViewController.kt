package com.example.shared

import androidx.compose.ui.window.ComposeUIViewController
import com.example.shared.firebase.FirebaseAuthGateway
import com.example.shared.firebase.FirebaseBarbershopRepository
import com.example.shared.ui.SharedApp
import com.example.shared.ui.SharedAppState
import kotlinx.coroutines.MainScope
import platform.UIKit.UIViewController

// Un único estado para toda la app, aunque SwiftUI vuelva a crear el controlador
internal val appState by lazy {
    SharedAppState(FirebaseAuthGateway(), FirebaseBarbershopRepository(), MainScope())
}

/** Requiere haber llamado antes a FirebaseApp.configure(). */
fun MainViewController(): UIViewController = ComposeUIViewController {
    SharedApp(appState)
}
