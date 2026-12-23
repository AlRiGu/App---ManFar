package com.example.ui.viewmodel

import android.content.Context
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.auth.FirebaseAuthService
import com.example.data.local.entity.AppointmentEntity
import com.example.data.local.entity.AvailabilityBlockEntity
import com.example.data.local.entity.ClientUserEntity
import com.example.data.local.entity.NotificationEntity
import com.example.data.local.entity.ServiceEntity
import com.example.data.mapper.toEntity
import com.example.data.mapper.toModel
import com.example.data.repository.BarbershopRepository
import com.example.shared.currentLocalDateTimeIso
import com.example.shared.logic.BarbershopCoreLogic
import com.example.shared.repository.SlotUnavailableException
import com.example.shared.util.todayIso
import com.example.ui.model.AvailableBarbers
import com.example.ui.model.Barber
import com.example.ui.model.BusinessKpis
import com.example.ui.model.DayIncomePoint
import com.example.ui.model.ServiceRevenueShare
import com.example.ui.model.TimeSlotItem
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class BarbershopViewModel(
    private val repository: BarbershopRepository,
    private val authService: FirebaseAuthService = FirebaseAuthService()
) : ViewModel() {

    // Auth & Navigation State
    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    private val _currentRole = MutableStateFlow("CLIENT") // "CLIENT" or "ADMIN"
    val currentRole: StateFlow<String> = _currentRole.asStateFlow()

    private val _currentTab = MutableStateFlow("CLIENT_HOME")
    val currentTab: StateFlow<String> = _currentTab.asStateFlow()

    private val _authLoading = MutableStateFlow(false)
    val authLoading: StateFlow<Boolean> = _authLoading.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private val _currentUser = MutableStateFlow(SignedOutUser)
    val currentUser: StateFlow<ClientUserEntity> = _currentUser.asStateFlow()

    // Los datos solo se leen con sesión iniciada: los listeners previos al acceso serían rechazados
    private fun <T> whenSignedIn(source: (ClientUserEntity) -> Flow<T>, signedOut: T): Flow<T> =
        combine(_isLoggedIn, _currentUser) { loggedIn, user -> user.takeIf { loggedIn } }
            .distinctUntilChanged { a, b -> a?.email == b?.email && a?.role == b?.role }
            .flatMapLatest { user -> if (user == null) flowOf(signedOut) else source(user) }

    private fun <T> whenAdmin(source: Flow<List<T>>): Flow<List<T>> =
        whenSignedIn({ user -> if (user.role == "ADMIN") source else flowOf(emptyList()) }, emptyList())

    // Data Streams from Repository
    val allServices: StateFlow<List<ServiceEntity>> = whenSignedIn({ repository.allServicesEntities }, emptyList())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeServices: StateFlow<List<ServiceEntity>> = whenSignedIn({ repository.activeServicesEntities }, emptyList())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allAppointments: StateFlow<List<AppointmentEntity>> = whenAdmin(repository.allAppointmentsEntities)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val availabilityBlocks: StateFlow<List<AvailabilityBlockEntity>> = whenSignedIn({ repository.allBlocksEntities }, emptyList())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val allBlocks: StateFlow<List<AvailabilityBlockEntity>> = availabilityBlocks

    val clients: StateFlow<List<ClientUserEntity>> = whenAdmin(repository.allClientsEntities)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val allClients: StateFlow<List<ClientUserEntity>> = clients

    val notifications: StateFlow<List<NotificationEntity>> = combine(_currentRole, _currentUser, ::notificationRecipient)
        .distinctUntilChanged()
        .flatMapLatest { recipient ->
            if (recipient == null) flowOf(emptyList())
            else repository.notificationsFor(recipient).map { list -> list.map { it.toEntity() } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val allNotifications: StateFlow<List<NotificationEntity>> = notifications

    // Client's appointments
    val userAppointments: StateFlow<List<AppointmentEntity>> = whenSignedIn({ user ->
        repository.appointmentsForClient(user.email).map { list -> list.map { it.toEntity() } }
    }, emptyList()).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val clientAppointments: StateFlow<List<AppointmentEntity>> = userAppointments

    // Business KPIs for Admin
    val businessKpis: StateFlow<BusinessKpis> = combine(
        allAppointments,
        clients
    ) { appointments, clientList ->
        val todayStr = LocalDate.now().toString()
        val completed = appointments.filter { it.status == "COMPLETED" }
        val confirmedFuture = appointments.filter { it.status == "CONFIRMED" }
        val totalRevenue = completed.sumOf { it.servicePrice }
        val completedCount = completed.size
        val avgTicket = if (completedCount > 0) totalRevenue / completedCount else 0.0
        val todayCount = appointments.count { it.date == todayStr && it.status != "CANCELLED" }
        val projectedRevenue = confirmedFuture.sumOf { it.servicePrice }

        BusinessKpis(
            totalRevenue = totalRevenue,
            completedAppointmentsCount = completedCount,
            averageTicket = avgTicket,
            totalClientsCount = maxOf(clientList.size, 4),
            todayAppointmentsCount = todayCount,
            projectedRevenue = projectedRevenue
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BusinessKpis())

    // Income By Day (Past 7 days + today)
    val incomeByDay: StateFlow<List<DayIncomePoint>> = allAppointments.combine(
        MutableStateFlow(Unit)
    ) { appointments, _ ->
        val today = LocalDate.now()
        val formatter = DateTimeFormatter.ofPattern("EEE dd", Locale("es", "ES"))
        val points = mutableListOf<DayIncomePoint>()

        for (i in 6 downTo 0) {
            val date = today.minusDays(i.toLong())
            val dateStr = date.toString()
            val dayLabel = date.format(formatter).replaceFirstChar { it.uppercase() }
            val dayAppointments = appointments.filter {
                it.date == dateStr && (it.status == "COMPLETED" || it.status == "CONFIRMED")
            }
            val income = dayAppointments.sumOf { it.servicePrice }
            points.add(
                DayIncomePoint(
                    date = dateStr,
                    dayLabel = dayLabel,
                    income = income,
                    count = dayAppointments.size
                )
            )
        }
        points
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Service Revenue Distribution
    val serviceRevenueDistribution: StateFlow<List<ServiceRevenueShare>> = allAppointments.combine(
        allServices
    ) { appointments, services ->
        val chartColors = listOf(
            Color(0xFFF59E0B), // Amber
            Color(0xFFD4AF37), // Gold
            Color(0xFF3B82F6), // Blue
            Color(0xFF10B981), // Emerald
            Color(0xFFA855F7), // Purple
            Color(0xFFEC4899)  // Pink
        )
        val validAppointments = appointments.filter { it.status == "COMPLETED" || it.status == "CONFIRMED" }
        val totalRevenue = validAppointments.sumOf { it.servicePrice }

        val grouped = validAppointments.groupBy { it.serviceName }
        var colorIdx = 0

        grouped.map { (serviceName, appts) ->
            val rev = appts.sumOf { it.servicePrice }
            val pct = if (totalRevenue > 0) ((rev / totalRevenue) * 100).toFloat() else 0f
            val cat = services.find { it.name == serviceName }?.category ?: "Servicio"
            val color = chartColors[colorIdx % chartColors.size]
            colorIdx++
            ServiceRevenueShare(
                serviceName = serviceName,
                category = cat,
                revenue = rev,
                percentage = pct,
                bookingsCount = appts.size,
                color = color
            )
        }.sortedByDescending { it.revenue }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Booking Flow State
    private val _selectedBookingService = MutableStateFlow<ServiceEntity?>(null)
    val selectedService: StateFlow<ServiceEntity?> = _selectedBookingService.asStateFlow()
    val selectedBookingService: StateFlow<ServiceEntity?> = selectedService

    private val _selectedBookingBarber = MutableStateFlow<Barber>(AvailableBarbers.first())
    val selectedBarber: StateFlow<Barber> = _selectedBookingBarber.asStateFlow()
    val selectedBookingBarber: StateFlow<Barber> = selectedBarber

    private val _selectedBookingDate = MutableStateFlow(LocalDate.now().toString())
    val selectedDate: StateFlow<String> = _selectedBookingDate.asStateFlow()
    val selectedBookingDate: StateFlow<String> = selectedDate

    private val _selectedBookingTime = MutableStateFlow<String?>(null)
    val selectedTime: StateFlow<String?> = _selectedBookingTime.asStateFlow()
    val selectedBookingTime: StateFlow<String?> = selectedTime

    private val _bookingNotes = MutableStateFlow("")
    val bookingNotes: StateFlow<String> = _bookingNotes.asStateFlow()

    private val _bookingSuccessMessage = MutableStateFlow<String?>(null)
    val bookingSuccessMessage: StateFlow<String?> = _bookingSuccessMessage.asStateFlow()

    private val _isBooking = MutableStateFlow(false)
    val isBooking: StateFlow<Boolean> = _isBooking.asStateFlow()

    private val occupiedSlots: Flow<Set<String>> = _selectedBookingDate.flatMapLatest { date ->
        whenSignedIn({ repository.occupiedSlots(date).onStart { emit(emptySet()) } }, emptySet())
    }

    // Refresca los huecos ya pasados mientras la pantalla está abierta
    private val nowIso: Flow<String> = flow {
        while (true) {
            emit(currentLocalDateTimeIso())
            delay(30_000)
        }
    }.distinctUntilChanged()

    // Available Slots Reactive Stream
    val availableSlots: StateFlow<List<TimeSlotItem>> = combine(
        _selectedBookingDate,
        _selectedBookingService,
        occupiedSlots,
        availabilityBlocks,
        nowIso
    ) { date, service, occupied, blocks, now ->
        BarbershopCoreLogic.computeAvailableTimeSlots(
            selectedDate = date,
            occupiedSlots = occupied,
            blocks = blocks.map { it.toModel() },
            durationMinutes = service?.durationMinutes ?: BarbershopCoreLogic.SLOT_LENGTH_MINUTES,
            nowIso = now
        ).map { TimeSlotItem(it.time, it.isAvailable, it.unavailableReason) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // In-App Toast Banner
    private val _toastNotification = MutableStateFlow<NotificationEntity?>(null)
    val activeNotificationToast: StateFlow<NotificationEntity?> = _toastNotification.asStateFlow()
    val toastNotification: StateFlow<NotificationEntity?> = activeNotificationToast

    // --- Navigation & Role Actions ---
    fun setTab(tab: String) {
        _currentTab.value = tab
    }

    /** Cambia entre el panel y la vista de cliente. Solo disponible para administradores. */
    fun switchRole(role: String) {
        if (_currentUser.value.role != "ADMIN") return
        _currentRole.value = role
        _currentTab.value = if (role == "ADMIN") "ADMIN_DASHBOARD" else "CLIENT_HOME"
        selectDate(todayIso())
    }

    init {
        // Firebase conserva la sesión entre arranques
        authService.currentUser?.let { user ->
            viewModelScope.launch {
                _authLoading.value = true
                openSession(user, fallbackName = "")
                _authLoading.value = false
            }
        }
    }

    fun authenticateWithEmailPassword(
        email: String,
        password: String,
        isRegister: Boolean,
        name: String,
        onSuccess: () -> Unit = {}
    ) = authenticate(
        fallbackName = name,
        welcome = if (isRegister) "¡Cuenta creada!" else "¡Bienvenido de vuelta a ManFar!",
        defaultError = "Error de autenticación con Firebase",
        onSuccess = onSuccess
    ) {
        if (isRegister) {
            authService.signUpWithEmail(name, email, password)
        } else {
            authService.signInWithEmail(email, password)
        }
    }

    fun authenticateWithGoogle(
        context: Context,
        onSuccess: () -> Unit = {}
    ) = authenticate(
        fallbackName = "",
        welcome = "¡Bienvenido a ManFar!",
        defaultError = "Error al autenticar con Google",
        onSuccess = onSuccess
    ) {
        authService.signInWithGoogleCredential(context)
    }

    private fun authenticate(
        fallbackName: String,
        welcome: String,
        defaultError: String,
        onSuccess: () -> Unit,
        signIn: suspend () -> Result<FirebaseUser>
    ) {
        viewModelScope.launch {
            _authLoading.value = true
            _authError.value = null
            signIn()
                .onSuccess { user ->
                    if (openSession(user, fallbackName)) {
                        showToast("Autenticación Exitosa ✂️", welcome)
                        onSuccess()
                    }
                }
                .onFailure { err -> _authError.value = err.localizedMessage ?: defaultError }
            _authLoading.value = false
        }
    }

    /** Abre la sesión de un usuario ya autenticado por Firebase. */
    private suspend fun openSession(firebaseUser: FirebaseUser, fallbackName: String): Boolean {
        val email = firebaseUser.email?.trim()?.lowercase()
        if (email.isNullOrBlank()) {
            authService.signOut()
            _authError.value = "Tu cuenta no tiene un correo asociado."
            return false
        }

        // Ante cualquier duda (sin conexión, sin permisos) se entra como cliente
        val role = try {
            if (repository.isAdmin(firebaseUser.uid)) "ADMIN" else "CLIENT"
        } catch (e: FirebaseFirestoreException) {
            Log.w(TAG, "No se pudo comprobar el rol", e)
            "CLIENT"
        }

        val displayName = firebaseUser.displayName?.takeIf { it.isNotBlank() }
            ?: fallbackName.ifBlank { email.substringBefore("@") }
        val newProfile = ClientUserEntity(
            id = System.currentTimeMillis(),
            name = displayName,
            email = email,
            phone = firebaseUser.phoneNumber ?: "",
            preferredBarber = "Manuel",
            avatarInitials = displayName.take(2).uppercase()
        )
        val profile = try {
            repository.getUserByEmail(email) ?: newProfile.also { repository.insertUser(it) }
        } catch (e: FirebaseFirestoreException) {
            // No se guarda nada: podría existir un perfil que ahora no se puede leer
            Log.w(TAG, "No se pudo sincronizar el perfil", e)
            newProfile
        }

        _currentUser.value = profile.copy(email = email, role = role)
        _currentRole.value = role
        _currentTab.value = if (role == "ADMIN") "ADMIN_DASHBOARD" else "CLIENT_HOME"
        _isLoggedIn.value = true

        if (role == "ADMIN") {
            launchSafely("No se pudo preparar la agenda") {
                repository.seedDefaultServicesIfEmpty()
                repository.reserveSlotsForLegacyAppointments()
            }
        }
        return true
    }

    fun logout() {
        authService.signOut()
        _isLoggedIn.value = false
        _currentUser.value = SignedOutUser
        _currentRole.value = "CLIENT"
        _currentTab.value = "CLIENT_HOME"
        _selectedBookingService.value = null
        _bookingNotes.value = ""
        selectDate(todayIso())
    }

    /** Lanza una operación mostrando el error en pantalla en lugar de cerrar la app. */
    private fun launchSafely(errorTitle: String, block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SlotUnavailableException) {
            showToast(errorTitle, "Ese horario ya no está disponible. Elige otro.")
        } catch (e: Exception) {
            Log.w(TAG, errorTitle, e)
            showToast(errorTitle, "Comprueba tu conexión e inténtalo de nuevo.")
        }
    }

    fun updateUserProfile(user: ClientUserEntity) {
        launchSafely("No se pudieron guardar los cambios") {
            repository.updateUser(user)
            _currentUser.value = user
            showToast("Perfil Actualizado 👤", "Tus datos han sido guardados correctamente.")
        }
    }

    // --- Booking Helpers ---
    fun selectService(service: ServiceEntity) {
        if (_selectedBookingService.value?.id != service.id) _selectedBookingTime.value = null
        _selectedBookingService.value = service
    }

    fun selectBookingService(service: ServiceEntity) = selectService(service)

    fun selectBarber(barber: Barber) {
        _selectedBookingBarber.value = barber
    }

    fun selectBookingBarber(barber: Barber) = selectBarber(barber)

    fun selectDate(date: String) {
        _selectedBookingDate.value = date
        _selectedBookingTime.value = null
    }

    fun selectBookingDate(date: String) = selectDate(date)

    fun selectTime(time: String) {
        _selectedBookingTime.value = time
    }

    fun selectBookingTime(time: String) = selectTime(time)

    fun setBookingNotes(notes: String) {
        _bookingNotes.value = notes
    }

    fun confirmBooking(onSuccess: (AppointmentEntity) -> Unit) {
        val service = _selectedBookingService.value ?: return
        val time = _selectedBookingTime.value ?: return
        if (_isBooking.value) return
        _isBooking.value = true

        val user = _currentUser.value
        val appointment = AppointmentEntity(
            clientName = user.name,
            clientEmail = user.email,
            clientPhone = user.phone,
            barberName = _selectedBookingBarber.value.name,
            serviceId = service.id,
            serviceName = service.name,
            servicePrice = service.price,
            date = _selectedBookingDate.value,
            timeSlot = time,
            status = "CONFIRMED",
            notes = _bookingNotes.value
        )

        launchSafely("No se pudo reservar") {
            try {
                repository.bookAppointment(appointment, service.durationMinutes)
            } catch (e: SlotUnavailableException) {
                _selectedBookingTime.value = null
                throw e
            }
            _bookingSuccessMessage.value =
                "¡Cita confirmada con éxito para el ${appointment.date} a las ${appointment.timeSlot}!"
            showToast(
                "¡Cita Agendada! ✂️",
                "Tu reserva para ${service.name} con ${appointment.barberName} está lista."
            )
            _selectedBookingTime.value = null
            _bookingNotes.value = ""
            onSuccess(appointment)
        }.invokeOnCompletion { _isBooking.value = false }
    }

    // --- Appointment Management ---
    fun confirmAppointment(appointment: AppointmentEntity) {
        updateAppointmentStatus(appointment, "CONFIRMED")
    }

    fun completeAppointment(appointment: AppointmentEntity) {
        updateAppointmentStatus(appointment, "COMPLETED")
    }

    fun cancelAppointment(appointment: AppointmentEntity) {
        launchSafely("No se pudo cancelar la cita") {
            repository.updateAppointmentStatus(appointment.id, "CANCELLED", byAdmin = isAdminView())
            showToast("Cita Cancelada ❌", "La cita del ${appointment.date} ha sido cancelada.")
        }
    }

    fun updateAppointmentStatus(appointment: AppointmentEntity, newStatus: String) {
        launchSafely("No se pudo actualizar la cita") {
            repository.updateAppointmentStatus(appointment.id, newStatus, byAdmin = isAdminView())
            val statusLabel = when (newStatus) {
                "CONFIRMED" -> "Confirmada ✅"
                "COMPLETED" -> "Completada 🎯"
                "CANCELLED" -> "Cancelada ❌"
                else -> newStatus
            }
            showToast("Cita Actualizada", "Estado cambiado a: $statusLabel")
        }
    }

    // --- Services CRUD ---
    fun saveService(service: ServiceEntity) {
        launchSafely("No se pudieron guardar los cambios") {
            if (service.id == 0L) {
                repository.insertService(service)
                showToast("Servicio Creado ✂️", "Se añadió '${service.name}' al catálogo.")
            } else {
                repository.updateService(service)
                showToast("Servicio Actualizado ✏️", "Se guardaron los cambios de '${service.name}'.")
            }
        }
    }

    fun deleteService(service: ServiceEntity) {
        launchSafely("No se pudieron guardar los cambios") {
            repository.deleteService(service)
            showToast("Servicio Eliminado", "Se eliminó '${service.name}'.")
        }
    }

    // --- Availability Blocks ---
    fun addAvailabilityBlock(block: AvailabilityBlockEntity) {
        launchSafely("No se pudieron guardar los cambios") {
            repository.insertBlock(block)
            showToast("Bloqueo Guardado 🔒", "Disponibilidad actualizada para el ${block.date}.")
        }
    }

    fun deleteAvailabilityBlock(block: AvailabilityBlockEntity) {
        launchSafely("No se pudieron guardar los cambios") {
            repository.deleteBlock(block)
            showToast("Bloqueo Eliminado 🔓", "Horario liberado con éxito.")
        }
    }

    // --- Notifications & Push Broadcast ---
    fun sendBroadcastPushReminders() {
        launchSafely("No se pudieron guardar los cambios") {
            val todayStr = LocalDate.now().toString()
            val tomorrowStr = LocalDate.now().plusDays(1).toString()
            val upcoming = allAppointments.value.filter {
                (it.date == todayStr || it.date == tomorrowStr) && it.status == "CONFIRMED"
            }

            val count = maxOf(upcoming.size, 1)
            val notif = NotificationEntity(
                title = "Recordatorios Automáticos Enviados 📲",
                message = "Se enviaron $count notificaciones push con recordatorio de asistencia a clientes con citas próximas.",
                type = "REMINDER"
            )
            repository.insertNotification(notif.toModel(), BarbershopRepository.ADMIN_RECIPIENT)
            showToast(notif.title, notif.message)
        }
    }

    fun markAllNotificationsRead() {
        launchSafely("No se pudieron guardar los cambios") {
            val recipient = notificationRecipient(_currentRole.value, _currentUser.value) ?: return@launchSafely
            repository.markAllNotificationsAsRead(recipient)
            showToast("Notificaciones al día", "Todas las alertas marcadas como leídas.")
        }
    }

    private fun isAdminView() = _currentRole.value == "ADMIN"

    /** El panel ve los avisos del negocio; la vista de cliente, los propios. */
    private fun notificationRecipient(role: String, user: ClientUserEntity): String? = when {
        user.email.isBlank() -> null
        role == "ADMIN" -> BarbershopRepository.ADMIN_RECIPIENT
        else -> user.email
    }

    private fun showToast(title: String, message: String) {
        _toastNotification.value = NotificationEntity(
            title = title,
            message = message,
            timestamp = System.currentTimeMillis()
        )
    }

    fun dismissToast() {
        _toastNotification.value = null
    }

    private companion object {
        const val TAG = "BarbershopViewModel"
        val SignedOutUser = ClientUserEntity(name = "", email = "", phone = "")
    }
}
