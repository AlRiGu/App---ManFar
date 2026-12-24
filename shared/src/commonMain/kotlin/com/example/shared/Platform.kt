package com.example.shared

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform

expect fun currentTimeMillis(): Long

/** Fecha y hora local del dispositivo con formato "yyyy-MM-ddTHH:mm". */
expect fun currentLocalDateTimeIso(): String
