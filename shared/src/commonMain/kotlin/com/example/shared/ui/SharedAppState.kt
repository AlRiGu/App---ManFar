package com.example.shared.ui

import com.example.shared.auth.AuthAccount
import com.example.shared.auth.AuthFailure
import com.example.shared.auth.AuthGateway
import com.example.shared.currentTimeMillis
import com.example.shared.model.AppointmentModel
import com.example.shared.model.AvailabilityBlockModel
import com.example.shared.model.ClientUserModel
import com.example.shared.model.NotificationModel
import com.example.shared.model.ServiceModel
import com.example.shared.repository.ADMIN_RECIPIENT
import com.example.shared.repository.ISessionRepository
import com.example.shared.repository.SlotUnavailableException
import com.example.shared.util.todayIso
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Sesión, datos y operaciones de [SharedApp]. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedAppState(
    private val auth: AuthGateway,
    private val repository: ISessionRepository,
    private val scope: CoroutineScope
) {
    private val _user = MutableStateFlow<ClientUserModel?>(null)

    /** Usuario con sesión abierta, o null. Su rol solo lo decide [ISessionRepository.isAdmin]. */
    val user: StateFlow<ClientUserModel?> = _user.asStateFlow()

    private val _isAdminView = MutableStateFlow(false)
    val isAdminView: StateFlow<Boolean> = _isAdminView.asStateFlow()

    private val _isAuthenticating = MutableStateFlow(false)
    val isAuthenticating: StateFlow<Boolean> = _isAuthenticating.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private val _toast = MutableStateFlow<NotificationModel?>(null)
    val toast: StateFlow<NotificationModel?> = _toast.asStateFlow()

    private val _isBooking = MutableStateFlow(false)
    val isBooking: StateFlow<Boolean> = _isBooking.asStateFlow()

    private val _selectedDate = MutableStateFlow(todayIso())
    val selectedDate: StateFlow<String> = _selectedDate.asStateFlow()

    val services: StateFlow<List<ServiceModel>> = whenSignedIn(emptyList()) { repository.allServices }

    val blocks: StateFlow<List<AvailabilityBlockModel>> = whenSignedIn(emptyList()) { repository.allBlocks }

    /** Todas las citas para un administrador; solo las propias para un cliente. */
    val appointments: StateFlow<List<AppointmentModel>> = whenSignedIn(emptyList()) { user ->
        if (user.isAdmin) repository.allAppointments else repository.appointmentsForClient(user.email)
    }

    val clients: StateFlow<List<ClientUserModel>> = whenSignedIn(emptyList()) { user ->
        if (user.isAdmin) repository.allClients else flowOf(emptyList())
    }

    val notifications: StateFlow<List<NotificationModel>> = _isAdminView.flatMapLatest { adminView ->
        signedInFlow(emptyList()) { user -> repository.notificationsFor(recipientFor(user, adminView)) }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val occupiedSlots: StateFlow<Set<String>> = _selectedDate.flatMapLatest { date ->
        signedInFlow(emptySet()) { repository.occupiedSlots(date).onStart { emit(emptySet()) } }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5000), emptySet())

    init {
        auth.currentAccount?.let { account ->
            authenticate(fallbackName = "") { account }
        }
    }

    // Los datos solo se leen con sesión iniciada: sin ella, Firestore rechaza las lecturas
    private fun <T> signedInFlow(signedOut: T, source: (ClientUserModel) -> Flow<T>): Flow<T> =
        _user.distinctUntilChanged { a, b -> a?.email == b?.email && a?.role == b?.role }
            .flatMapLatest { user -> if (user == null) flowOf(signedOut) else source(user) }

    private fun <T> whenSignedIn(signedOut: T, source: (ClientUserModel) -> Flow<T>): StateFlow<T> =
        signedInFlow(signedOut, source).stateIn(scope, SharingStarted.WhileSubscribed(5000), signedOut)

    // --- Sesión ---
    fun authenticate(email: String, password: String, isRegister: Boolean, name: String) =
        authenticate(fallbackName = name) {
            if (isRegister) auth.signUp(name, email, password) else auth.signIn(email, password)
        }

    private fun authenticate(fallbackName: String, signIn: suspend () -> AuthAccount) {
        if (_isAuthenticating.value) return
        _isAuthenticating.value = true
        _authError.value = null
        scope.launch {
            try {
                openSession(signIn(), fallbackName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthFailure) {
                _authError.value = e.message
            } catch (e: Exception) {
                logError("No se pudo iniciar la sesión", e)
                _authError.value = "No se pudo iniciar la sesión. Inténtalo de nuevo."
            } finally {
                _isAuthenticating.value = false
            }
        }
    }

    private suspend fun openSession(account: AuthAccount, fallbackName: String) {
        val email = account.email?.trim()?.lowercase()
        if (email.isNullOrBlank()) {
            auth.signOut()
            throw AuthFailure("Tu cuenta no tiene un correo asociado.")
        }

        // Ante cualquier duda (sin conexión, sin permisos) se entra como cliente
        val isAdmin = orNull("No se pudo comprobar el rol") { repository.isAdmin(account.uid) } == true

        val name = account.displayName?.takeIf { it.isNotBlank() }
            ?: fallbackName.ifBlank { email.substringBefore("@") }
        val newProfile = ClientUserModel(
            id = currentTimeMillis(),
            name = name,
            email = email,
            phone = account.phone.orEmpty(),
            preferredBarber = "Manuel",
            avatarInitials = name.take(2).uppercase()
        )
        // Si falla la lectura no se guarda nada: podría existir un perfil que ahora no se ve
        val profile = orNull("No se pudo sincronizar el perfil") {
            repository.findClient(email) ?: newProfile.also { repository.insertUser(it) }
        } ?: newProfile

        _selectedDate.value = todayIso()
        _isAdminView.value = isAdmin
        _user.value = profile.copy(email = email, role = if (isAdmin) ROLE_ADMIN else ROLE_CLIENT)
    }

    /** Cambia entre el panel y la vista de cliente. Solo disponible para administradores. */
    fun showAdminView(show: Boolean) {
        if (_user.value?.isAdmin != true) return
        _isAdminView.value = show
        _selectedDate.value = todayIso()
    }

    fun logout() {
        _user.value = null
        _isAdminView.value = false
        _authError.value = null
        _toast.value = null
        scope.launch { orNull("No se pudo cerrar la sesión") { auth.signOut() } }
    }

    // --- Cliente ---
    fun selectDate(date: String) {
        _selectedDate.value = date
    }

    fun updateProfile(updated: ClientUserModel) = launchSafely("No se pudieron guardar los cambios") {
        val current = _user.value ?: return@launchSafely
        // El correo y el rol no se cambian desde el perfil
        val profile = updated.copy(email = current.email, role = current.role)
        repository.updateUser(profile)
        if (_user.value?.email == current.email) _user.value = profile
        showToast("Perfil Actualizado", "Tus datos personales se han guardado.")
    }

    /** [onFinished] recibe true si la cita ha quedado reservada. */
    fun book(service: ServiceModel, barberName: String, time: String, notes: String, onFinished: (Boolean) -> Unit) {
        val client = _user.value ?: return
        if (_isBooking.value) return
        _isBooking.value = true
        val date = _selectedDate.value
        launchSafely("No se pudo reservar") {
            var booked = false
            try {
                repository.bookAppointment(
                    AppointmentModel(
                        clientName = client.name,
                        clientEmail = client.email,
                        clientPhone = client.phone,
                        barberName = barberName,
                        serviceId = service.id,
                        serviceName = service.name,
                        servicePrice = service.price,
                        date = date,
                        timeSlot = time,
                        notes = notes,
                        status = "CONFIRMED"
                    ),
                    service.durationMinutes
                )
                booked = true
                showToast("¡Cita Confirmada!", "$date • $time con $barberName")
            } finally {
                _isBooking.value = false
                onFinished(booked)
            }
        }
    }

    // --- Citas ---
    fun updateAppointmentStatus(appointment: AppointmentModel, status: String) =
        launchSafely("No se pudo actualizar la cita") {
            repository.updateAppointmentStatus(appointment.id, status, byAdmin = _isAdminView.value)
            when (status) {
                "CONFIRMED" -> showToast("Cita Confirmada", "Cita de ${appointment.clientName} confirmada.")
                "COMPLETED" -> showToast("Cita Completada", "Servicio completado. Ingreso registrado.")
                "CANCELLED" -> showToast("Cita Cancelada", "La cita del ${appointment.date} ha sido cancelada.")
            }
        }

    // --- Administración ---
    fun saveService(service: ServiceModel) = launchSafely("No se pudieron guardar los cambios") {
        if (service.id == 0L) repository.insertService(service) else repository.updateService(service)
        showToast("Catálogo Actualizado", "El servicio '${service.name}' fue guardado.")
    }

    fun deleteService(service: ServiceModel) = launchSafely("No se pudieron guardar los cambios") {
        repository.deleteService(service)
        showToast("Servicio Eliminado", "Se eliminó '${service.name}' del catálogo.")
    }

    fun addBlock(block: AvailabilityBlockModel) = launchSafely("No se pudieron guardar los cambios") {
        repository.insertBlock(block)
        showToast("Bloqueo Guardado", "Horario bloqueado para ${block.date}.")
    }

    fun deleteBlock(block: AvailabilityBlockModel) = launchSafely("No se pudieron guardar los cambios") {
        repository.deleteBlock(block)
        showToast("Bloqueo Eliminado", "Horario desbloqueado.")
    }

    // --- Avisos ---
    fun markNotificationsAsRead() = launchSafely("No se pudieron guardar los cambios") {
        val user = _user.value ?: return@launchSafely
        repository.markAllNotificationsAsRead(recipientFor(user, _isAdminView.value))
    }

    fun dismissToast() {
        _toast.value = null
    }

    private fun showToast(title: String, message: String) {
        _toast.value = NotificationModel(title = title, message = message, timestamp = currentTimeMillis())
    }

    /** El panel ve los avisos del negocio; la vista de cliente, los propios. */
    private fun recipientFor(user: ClientUserModel, adminView: Boolean) =
        if (adminView && user.isAdmin) ADMIN_RECIPIENT else user.email

    /** Lanza una operación mostrando el error en pantalla en lugar de cerrar la app. */
    private fun launchSafely(errorTitle: String, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SlotUnavailableException) {
                showToast(errorTitle, "Ese horario ya no está disponible. Elige otro.")
            } catch (e: Exception) {
                logError(errorTitle, e)
                showToast(errorTitle, "Comprueba tu conexión e inténtalo de nuevo.")
            }
        }
    }

    private suspend fun <T> orNull(errorTitle: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logError(errorTitle, e)
        null
    }

    private fun logError(title: String, error: Throwable) = println("ManFar: $title: $error")

    private companion object {
        const val ROLE_ADMIN = "ADMIN"
        const val ROLE_CLIENT = "CLIENT"
        val ClientUserModel.isAdmin get() = role == ROLE_ADMIN
    }
}
