package com.example.shared

import com.example.shared.model.AvailabilityBlockModel
import com.example.shared.ui.SharedAppState
import com.example.shared.util.plusDaysIso
import com.example.shared.util.todayIso
import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.auth.auth
import dev.gitlive.firebase.firestore.firestore
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

fun useEmulators() {
    Firebase.auth.useEmulator("127.0.0.1", 9099)
    Firebase.firestore.useEmulator("127.0.0.1", 8080)
}

fun runSelfTest() {
    val s = appState
    fun log(m: String) = println("SELFTEST $m")
    fun check(ok: Boolean, m: String) = if (ok) log("OK $m") else throw IllegalStateException(m)
    suspend fun enter(e: String, p: String, reg: Boolean = false) { s.authenticate(e, p, reg, "Ana Prueba"); s.isAuthenticating.first { !it } }
    MainScope().launch {
        try {
            enter("ana@test.com", "MALACLAVE"); check(s.user.value == null, "clave mala no entra: ${s.authError.value}")
            enter("nadie@test.com", "secreta1"); check(s.user.value == null, "cuenta inexistente no entra: ${s.authError.value}")
            enter("admin@test.com", "secreta1", true); check(s.user.value == null, "correo repetido: ${s.authError.value}")
            enter("ana@test.com", "secreta1", true); check(s.user.value?.role == "CLIENT", "alta de cliente ${s.authError.value}")
            s.showAdminView(true); check(!s.isAdminView.value, "cliente sin panel")
            val svc = withTimeout(20000) { s.services.first { it.isNotEmpty() } }.first()
            check(svc.price == 32.0 && svc.durationMinutes == 60 && svc.isActive, "servicio leido $svc")
            val day = plusDaysIso(todayIso(), 3); s.selectDate(day)
            suspend fun book(t: String): Boolean { var r: Boolean? = null; s.book(svc, "Manuel", t, "nota") { r = it }; withTimeout(20000) { while (r == null) delay(50) }; return r!! }
            check(book("10:30"), "reserva: ${s.toast.value}")
            check(!book("11:15"), "hora ocupada rechazada sin cerrar la app: ${s.toast.value?.message}")
            check(withTimeout(20000) { s.occupiedSlots.first { it.size == 2 } } == setOf("10:30", "11:15"), "huecos ocupados")
            val a = withTimeout(20000) { s.appointments.first { it.isNotEmpty() } }.single()
            check(a.servicePrice == 32.0 && a.notes == "nota", "cita leida $a")
            check(withTimeout(20000) { s.notifications.first { it.isNotEmpty() } }.first().appointmentId == a.id, "aviso al cliente")
            s.updateAppointmentStatus(a, "CANCELLED"); withTimeout(20000) { s.occupiedSlots.first { it.isEmpty() } }; log("OK cancelar libera")
            check(book("12:00"), "segunda reserva")
            s.updateProfile(s.user.value!!.copy(phone = "600000000")); withTimeout(20000) { s.user.first { it?.phone == "600000000" } }; log("OK perfil")
            s.logout(); delay(500); check(Firebase.auth.currentUser == null, "cerrar sesion")
            enter("admin@test.com", "secreta1"); check(s.isAdminView.value, "admin entra al panel ${s.authError.value}")
            val b = withTimeout(20000) { s.appointments.first { l -> l.any { it.status == "CONFIRMED" } } }.first { it.status == "CONFIRMED" }
            check(withTimeout(20000) { s.notifications.first { it.isNotEmpty() } }.isNotEmpty(), "avisos del negocio")
            s.updateAppointmentStatus(b, "COMPLETED"); withTimeout(20000) { s.appointments.first { l -> l.any { it.status == "COMPLETED" } } }; log("OK admin completa")
            s.saveService(svc.copy(price = 33.5)); withTimeout(20000) { s.services.first { it.first().price == 33.5 } }; log("OK editar servicio")
            s.addBlock(AvailabilityBlockModel(date = day, startTime = "16:00", endTime = "17:00", reason = "x")); val bl = withTimeout(20000) { s.blocks.first { it.isNotEmpty() } }.first(); log("OK bloqueo creado")
            s.selectDate(day); check(!book("15:45"), "bloqueo respetado")
            s.deleteBlock(bl); withTimeout(20000) { s.blocks.first { it.isEmpty() } }; log("OK bloqueo borrado")
            s.markNotificationsAsRead(); withTimeout(20000) { s.notifications.first { l -> l.all { it.isRead } } }; log("OK avisos leidos")
            check(withTimeout(20000) { s.clients.first { it.size >= 2 } }.any { it.phone == "600000000" }, "clientes del panel")
            s.logout(); delay(500); enter("ana@test.com", "secreta1"); check(s.user.value?.phone == "600000000", "perfil recuperado")
            log("FIN CORRECTO")
        } catch (e: Throwable) { log("FALLO $e authError=${s.authError.value} toast=${s.toast.value}") }
    }
}
