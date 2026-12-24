package com.example.shared

import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AndroidPlatform : Platform {
    override val name: String = "Android ${Build.VERSION.SDK_INT}"
}

actual fun getPlatform(): Platform = AndroidPlatform()

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun currentLocalDateTimeIso(): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).format(Date())
