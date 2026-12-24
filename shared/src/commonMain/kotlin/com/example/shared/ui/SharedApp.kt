package com.example.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.shared.logic.BarbershopCoreLogic
import com.example.shared.model.AvailableBarbers
import com.example.shared.model.BusinessKpis
import com.example.shared.model.ClientUserModel
import com.example.shared.model.DayIncomePoint
import com.example.shared.model.ServiceModel
import com.example.shared.model.ServiceRevenueShare
import com.example.shared.ui.components.NotificationsCenterDialog
import com.example.shared.ui.components.ToastNotificationBanner
import com.example.shared.ui.screens.AdminAvailabilityScreen
import com.example.shared.ui.screens.AdminCalendarScreen
import com.example.shared.ui.screens.AdminClientsScreen
import com.example.shared.ui.screens.AdminDashboardScreen
import com.example.shared.ui.screens.AdminServicesCrudScreen
import com.example.shared.ui.screens.AuthScreen
import com.example.shared.ui.screens.BookingFlowScreen
import com.example.shared.ui.screens.ClientHomeScreen
import com.example.shared.ui.screens.ClientMyAppointmentsScreen
import com.example.shared.ui.screens.ClientProfileScreen
import com.example.shared.ui.theme.DarkBorder
import com.example.shared.ui.theme.DarkObsidian
import com.example.shared.ui.theme.DarkSurface
import com.example.shared.ui.theme.DarkSurfaceElevated
import com.example.shared.ui.theme.GoldLight
import com.example.shared.ui.theme.ManFarBarbershopTheme
import com.example.shared.ui.theme.TextMuted
import com.example.shared.ui.theme.TextSilver
import com.example.shared.currentLocalDateTimeIso
import com.example.shared.util.generateBookingDays
import com.example.shared.util.plusDaysIso
import com.example.shared.util.todayIso
import kotlinx.coroutines.delay

/** App completa sobre [SharedAppState]. La usa iOS; Android tiene su propia MainActivity. */
@Composable
fun SharedApp(state: SharedAppState) {
    ManFarBarbershopTheme {
        val signedInUser by state.user.collectAsState()
        val isAuthenticating by state.isAuthenticating.collectAsState()
        val authError by state.authError.collectAsState()

        val user = signedInUser
        if (user == null) {
            Box(modifier = Modifier.fillMaxSize().background(DarkObsidian)) {
                AuthScreen(
                    onEmailPasswordAuth = state::authenticate,
                    externalErrorMessage = authError,
                    isLoading = isAuthenticating,
                    modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                )
            }
        } else {
            // Cada cuenta empieza con la navegación y la reserva en blanco
            key(user.email) { SignedInApp(state, user) }
        }
    }
}

@Composable
private fun SignedInApp(state: SharedAppState, currentUser: ClientUserModel) {
    val today = remember { todayIso() }
    val isAdminView by state.isAdminView.collectAsState()
    val services by state.services.collectAsState()
    val activeServices = remember(services) { services.filter { it.isActive } }
    val appointments by state.appointments.collectAsState()
    val ownAppointments = remember(appointments, currentUser.email) {
        appointments.filter { it.clientEmail.equals(currentUser.email, ignoreCase = true) }
    }
    val availabilityBlocks by state.blocks.collectAsState()
    val clientsList by state.clients.collectAsState()
    val notifications by state.notifications.collectAsState()
    val occupiedSlots by state.occupiedSlots.collectAsState()
    val selectedDate by state.selectedDate.collectAsState()
    val isBooking by state.isBooking.collectAsState()
    val toast by state.toast.collectAsState()

    var activeTab by remember { mutableStateOf(if (isAdminView) "ADMIN_DASHBOARD" else "CLIENT_HOME") }
    var selectedService by remember { mutableStateOf<ServiceModel?>(null) }
    var selectedBarber by remember { mutableStateOf(AvailableBarbers.first()) }
    var selectedTime by remember { mutableStateOf<String?>(null) }
    var bookingNotes by remember { mutableStateOf("") }
    var showNotificationsDialog by remember { mutableStateOf(false) }

    // Refresca los huecos ya pasados mientras la pantalla está abierta
    val nowIso by produceState(currentLocalDateTimeIso()) {
        while (true) {
            delay(30_000)
            value = currentLocalDateTimeIso()
        }
    }
    val availableSlots = remember(selectedDate, selectedService, occupiedSlots, availabilityBlocks, nowIso) {
        BarbershopCoreLogic.computeAvailableTimeSlots(
            selectedDate = selectedDate,
            occupiedSlots = occupiedSlots,
            blocks = availabilityBlocks,
            durationMinutes = selectedService?.durationMinutes ?: BarbershopCoreLogic.SLOT_LENGTH_MINUTES,
            nowIso = nowIso
        )
    }

    fun startBooking(service: ServiceModel?) {
        selectedService = service
        selectedTime = null
        activeTab = "CLIENT_BOOKING"
    }

    fun showAdminView(show: Boolean) {
        state.showAdminView(show)
        selectedTime = null
        activeTab = if (show) "ADMIN_DASHBOARD" else "CLIENT_HOME"
    }

    // Computed KPIs for Admin
    val kpis = remember(appointments, clientsList) {
        val completed = appointments.filter { it.status == "COMPLETED" }
        val confirmed = appointments.filter { it.status == "CONFIRMED" }
        val rev = completed.sumOf { it.servicePrice }
        val avg = if (completed.isNotEmpty()) rev / completed.size else 0.0
        BusinessKpis(
            totalRevenue = rev,
            completedAppointmentsCount = completed.size,
            averageTicket = avg,
            totalClientsCount = clientsList.size,
            todayAppointmentsCount = appointments.count { it.date == today && it.status != "CANCELLED" },
            projectedRevenue = confirmed.sumOf { it.servicePrice }
        )
    }

    val incomeByDay = remember(appointments) {
        val daysList = generateBookingDays(plusDaysIso(today, -6), count = 7)
            .map { it.isoDate to "${it.dayOfWeek} ${it.dayNumber}" }
        daysList.map { (dateIso, label) ->
            val dayAppts = appointments.filter {
                it.date == dateIso && (it.status == "COMPLETED" || it.status == "CONFIRMED")
            }
            DayIncomePoint(
                date = dateIso,
                dayLabel = label,
                income = dayAppts.sumOf { it.servicePrice },
                count = dayAppts.size
            )
        }
    }

    val serviceRevenueDistribution = remember(appointments, services) {
        val valid = appointments.filter { it.status == "COMPLETED" || it.status == "CONFIRMED" }
        val totalRev = valid.sumOf { it.servicePrice }
        val grouped = valid.groupBy { it.serviceName }
        grouped.map { (name, list) ->
            val rev = list.sumOf { it.servicePrice }
            val pct = if (totalRev > 0) ((rev / totalRev) * 100).toFloat() else 0f
            val cat = services.find { it.name == name }?.category ?: "Servicio"
            ServiceRevenueShare(
                serviceName = name,
                category = cat,
                revenue = rev,
                percentage = pct,
                bookingsCount = list.size,
                colorHex = 0xFFD4AF37
            )
        }.sortedByDescending { it.revenue }
    }

    Scaffold(
        containerColor = DarkObsidian,
        bottomBar = {
            NavigationBar(
                containerColor = DarkSurfaceElevated,
                contentColor = GoldLight,
                tonalElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, DarkBorder, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                    .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            ) {
                if (isAdminView) {
                    // Admin navigation tabs
                    NavigationBarItem(
                        selected = activeTab == "ADMIN_DASHBOARD",
                        onClick = { activeTab = "ADMIN_DASHBOARD" },
                        icon = { Icon(Icons.Default.Dashboard, contentDescription = "Dashboard", modifier = Modifier.size(22.dp)) },
                        label = { Text("Dashboard", fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DarkObsidian,
                            selectedTextColor = GoldLight,
                            indicatorColor = GoldLight,
                            unselectedIconColor = TextSilver,
                            unselectedTextColor = TextMuted
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )

                    NavigationBarItem(
                        selected = activeTab == "ADMIN_CALENDAR",
                        onClick = { activeTab = "ADMIN_CALENDAR" },
                        icon = { Icon(Icons.Default.CalendarMonth, contentDescription = "Calendario", modifier = Modifier.size(22.dp)) },
                        label = { Text("Calendario", fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DarkObsidian,
                            selectedTextColor = GoldLight,
                            indicatorColor = GoldLight,
                            unselectedIconColor = TextSilver,
                            unselectedTextColor = TextMuted
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )

                    NavigationBarItem(
                        selected = activeTab == "ADMIN_SERVICES",
                        onClick = { activeTab = "ADMIN_SERVICES" },
                        icon = { Icon(Icons.Default.ContentCut, contentDescription = "Servicios", modifier = Modifier.size(22.dp)) },
                        label = { Text("Servicios", fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DarkObsidian,
                            selectedTextColor = GoldLight,
                            indicatorColor = GoldLight,
                            unselectedIconColor = TextSilver,
                            unselectedTextColor = TextMuted
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )

                    NavigationBarItem(
                        selected = activeTab == "ADMIN_AVAILABILITY",
                        onClick = { activeTab = "ADMIN_AVAILABILITY" },
                        icon = { Icon(Icons.Default.Block, contentDescription = "Horarios", modifier = Modifier.size(22.dp)) },
                        label = { Text("Horarios", fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DarkObsidian,
                            selectedTextColor = GoldLight,
                            indicatorColor = GoldLight,
                            unselectedIconColor = TextSilver,
                            unselectedTextColor = TextMuted
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )

                    NavigationBarItem(
                        selected = activeTab == "ADMIN_CLIENTS",
                        onClick = { activeTab = "ADMIN_CLIENTS" },
                        icon = { Icon(Icons.Default.People, contentDescription = "Clientes", modifier = Modifier.size(22.dp)) },
                        label = { Text("Clientes", fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DarkObsidian,
                            selectedTextColor = GoldLight,
                            indicatorColor = GoldLight,
                            unselectedIconColor = TextSilver,
                            unselectedTextColor = TextMuted
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                } else {
                    // Client navigation tabs
                    NavigationBarItem(
                        selected = activeTab == "CLIENT_HOME",
                        onClick = { activeTab = "CLIENT_HOME" },
                        icon = { Icon(Icons.Default.Home, contentDescription = "Inicio", modifier = Modifier.size(22.dp)) },
                        label = { Text("Inicio", fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DarkObsidian,
                            selectedTextColor = GoldLight,
                            indicatorColor = GoldLight,
                            unselectedIconColor = TextSilver,
                            unselectedTextColor = TextMuted
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )

                    NavigationBarItem(
                        selected = activeTab == "CLIENT_APPOINTMENTS",
                        onClick = { activeTab = "CLIENT_APPOINTMENTS" },
                        icon = { Icon(Icons.Default.CalendarMonth, contentDescription = "Citas", modifier = Modifier.size(22.dp)) },
                        label = { Text("Mis Citas", fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DarkObsidian,
                            selectedTextColor = GoldLight,
                            indicatorColor = GoldLight,
                            unselectedIconColor = TextSilver,
                            unselectedTextColor = TextMuted
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )

                    NavigationBarItem(
                        selected = activeTab == "CLIENT_PROFILE",
                        onClick = { activeTab = "CLIENT_PROFILE" },
                        icon = { Icon(Icons.Default.Person, contentDescription = "Perfil", modifier = Modifier.size(22.dp)) },
                        label = { Text("Perfil", fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DarkObsidian,
                            selectedTextColor = GoldLight,
                            indicatorColor = GoldLight,
                            unselectedIconColor = TextSilver,
                            unselectedTextColor = TextMuted
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
            }
        },
        floatingActionButton = {
            if (!isAdminView && activeTab != "CLIENT_BOOKING") {
                FloatingActionButton(
                    onClick = {
                        startBooking(activeServices.firstOrNull())
                    },
                    containerColor = GoldLight,
                    contentColor = DarkObsidian,
                    elevation = FloatingActionButtonDefaults.elevation(6.dp),
                    shape = CircleShape,
                    modifier = Modifier.size(54.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Reservar Cita")
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (activeTab) {
                "CLIENT_HOME" -> {
                    ClientHomeScreen(
                        user = currentUser,
                        activeServices = activeServices,
                        upcomingAppointments = ownAppointments,
                        onServiceSelect = { startBooking(it) },
                        onViewAllAppointments = { activeTab = "CLIENT_APPOINTMENTS" },
                        onOpenNotifications = { showNotificationsDialog = true },
                        onStartBooking = { startBooking(activeServices.firstOrNull()) }
                    )
                }

                "CLIENT_BOOKING" -> {
                    BookingFlowScreen(
                        services = activeServices,
                        selectedService = selectedService,
                        selectedBarber = selectedBarber,
                        selectedDate = selectedDate,
                        selectedTime = selectedTime,
                        notes = bookingNotes,
                        availableSlots = availableSlots,
                        user = currentUser,
                        onSelectService = {
                            selectedService = it
                            selectedTime = null
                        },
                        onSelectBarber = { selectedBarber = it },
                        onSelectDate = {
                            state.selectDate(it)
                            selectedTime = null
                        },
                        onSelectTime = { selectedTime = it },
                        onNotesChange = { bookingNotes = it },
                        onConfirmBooking = confirm@{
                            val service = selectedService ?: return@confirm
                            val time = selectedTime ?: return@confirm
                            state.book(service, selectedBarber.name, time, bookingNotes) { booked ->
                                if (booked) {
                                    selectedTime = null
                                    bookingNotes = ""
                                    activeTab = "CLIENT_APPOINTMENTS"
                                }
                            }
                        },
                        onBack = { activeTab = "CLIENT_HOME" },
                        isSubmitting = isBooking
                    )
                }

                "CLIENT_APPOINTMENTS" -> {
                    ClientMyAppointmentsScreen(
                        appointments = ownAppointments,
                        onCancelAppointment = { state.updateAppointmentStatus(it, "CANCELLED") },
                        onBookNewClick = { startBooking(activeServices.firstOrNull()) }
                    )
                }

                "CLIENT_PROFILE" -> {
                    ClientProfileScreen(
                        user = currentUser,
                        appointments = ownAppointments,
                        onUpdateProfile = { state.updateProfile(it) },
                        onSwitchToAdmin = if (currentUser.role == "ADMIN") {
                            { showAdminView(true) }
                        } else {
                            null
                        },
                        onLogout = { state.logout() }
                    )
                }

                "ADMIN_DASHBOARD" -> {
                    AdminDashboardScreen(
                        kpis = kpis,
                        incomeByDay = incomeByDay,
                        serviceRevenueDistribution = serviceRevenueDistribution,
                        recentAppointments = appointments,
                        onConfirmAppointment = { state.updateAppointmentStatus(it, "CONFIRMED") },
                        onCompleteAppointment = { state.updateAppointmentStatus(it, "COMPLETED") },
                        onCancelAppointment = { state.updateAppointmentStatus(it, "CANCELLED") },
                        onNavigateToCalendar = { activeTab = "ADMIN_CALENDAR" },
                        onNavigateToServices = { activeTab = "ADMIN_SERVICES" },
                        onNavigateToAvailability = { activeTab = "ADMIN_AVAILABILITY" },
                        onNavigateToClients = { activeTab = "ADMIN_CLIENTS" },
                        onSwitchToClient = { showAdminView(false) }
                    )
                }

                "ADMIN_CALENDAR" -> {
                    AdminCalendarScreen(
                        appointments = appointments,
                        selectedDate = selectedDate,
                        onSelectDate = { state.selectDate(it) },
                        onConfirmAppointment = { state.updateAppointmentStatus(it, "CONFIRMED") },
                        onCompleteAppointment = { state.updateAppointmentStatus(it, "COMPLETED") },
                        onCancelAppointment = { state.updateAppointmentStatus(it, "CANCELLED") },
                        onBack = { activeTab = "ADMIN_DASHBOARD" }
                    )
                }

                "ADMIN_SERVICES" -> {
                    AdminServicesCrudScreen(
                        services = services,
                        onSaveService = { state.saveService(it) },
                        onDeleteService = { state.deleteService(it) },
                        onBack = { activeTab = "ADMIN_DASHBOARD" }
                    )
                }

                "ADMIN_AVAILABILITY" -> {
                    AdminAvailabilityScreen(
                        blocks = availabilityBlocks,
                        onAddBlock = { state.addBlock(it) },
                        onDeleteBlock = { state.deleteBlock(it) },
                        onBack = { activeTab = "ADMIN_DASHBOARD" }
                    )
                }

                "ADMIN_CLIENTS" -> {
                    AdminClientsScreen(
                        clients = clientsList,
                        allAppointments = appointments,
                        onBack = { activeTab = "ADMIN_DASHBOARD" }
                    )
                }
            }

            // Toast Notification overlay
            ToastNotificationBanner(
                notification = toast,
                onDismiss = { state.dismissToast() },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(16.dp)
            )

            // Notifications Dialog
            if (showNotificationsDialog) {
                NotificationsCenterDialog(
                    notifications = notifications,
                    onDismiss = { showNotificationsDialog = false },
                    onMarkAllAsRead = { state.markNotificationsAsRead() }
                )
            }
        }
    }
}
