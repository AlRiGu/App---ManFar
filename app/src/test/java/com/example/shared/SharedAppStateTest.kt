package com.example.shared

import com.example.shared.auth.AuthAccount
import com.example.shared.auth.AuthFailure
import com.example.shared.auth.AuthGateway
import com.example.shared.model.AppointmentModel
import com.example.shared.model.AvailabilityBlockModel
import com.example.shared.model.ClientUserModel
import com.example.shared.model.NotificationModel
import com.example.shared.model.ServiceModel
import com.example.shared.repository.ISessionRepository
import com.example.shared.repository.SlotUnavailableException
import com.example.shared.ui.SharedAppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedAppStateTest {

    private val auth = FakeAuth()
    private val repository = FakeRepository()

    private fun state() = SharedAppState(auth, repository, CoroutineScope(Dispatchers.Unconfined))

    private fun SharedAppState.signIn(password: String = "secreta") =
        authenticate("Ana@Mail.com", password, isRegister = false, name = "")

    @Test
    fun `una contrasena incorrecta no abre sesion`() {
        val state = state()
        state.signIn(password = "otra-clave")

        assertNull(state.user.value)
        assertEquals("Credenciales incorrectas", state.authError.value)
        assertFalse(state.isAuthenticating.value)
    }

    @Test
    fun `una cuenta normal no puede abrir el panel`() {
        val state = state()
        state.signIn()
        state.showAdminView(true)

        assertEquals("CLIENT", state.user.value?.role)
        assertFalse(state.isAdminView.value)
    }

    @Test
    fun `una cuenta de administrador entra en el panel`() {
        repository.admins += "uid-ana"
        val state = state()
        state.signIn()

        assertEquals("ADMIN", state.user.value?.role)
        assertTrue(state.isAdminView.value)
    }

    @Test
    fun `si no se puede comprobar el rol se entra como cliente`() {
        repository.admins += "uid-ana"
        repository.failReads = true
        val state = state()
        state.signIn()

        assertEquals("CLIENT", state.user.value?.role)
        assertFalse(state.isAdminView.value)
        // Podría existir un perfil que ahora no se puede leer: no se sobrescribe
        assertTrue(repository.savedUsers.isEmpty())
    }

    @Test
    fun `editar el perfil no cambia el rol ni el correo`() {
        val state = state()
        state.signIn()
        state.updateProfile(state.user.value!!.copy(name = "Ana P", role = "ADMIN", email = "otra@mail.com"))

        val user = state.user.value!!
        assertEquals("Ana P", user.name)
        assertEquals("CLIENT", user.role)
        assertEquals("ana@mail.com", user.email)
        assertEquals("ana@mail.com", repository.savedUsers.last().email)
    }

    @Test
    fun `la sesion guardada se recupera y se puede cerrar`() {
        auth.currentAccount = ACCOUNT
        val state = state()
        assertNotNull(state.user.value)

        state.logout()
        assertNull(state.user.value)
        assertNull(auth.currentAccount)
    }

    @Test
    fun `reservar una hora ya ocupada avisa y permite reintentar`() {
        repository.slotTaken = true
        val state = state()
        state.signIn()
        var booked: Boolean? = null
        state.book(SERVICE, "Manuel", "10:30", "") { booked = it }

        assertEquals(false, booked)
        assertEquals("No se pudo reservar", state.toast.value?.title)
        assertFalse(state.isBooking.value)
    }

    private companion object {
        val ACCOUNT = AuthAccount("uid-ana", "Ana@Mail.com", "Ana", null)
        val SERVICE = ServiceModel(1, "Corte", "Cabello", 18.0, 30, "")
    }

    private class FakeAuth : AuthGateway {
        override var currentAccount: AuthAccount? = null

        override suspend fun signIn(email: String, password: String): AuthAccount {
            if (password != "secreta") throw AuthFailure("Credenciales incorrectas")
            return ACCOUNT.also { currentAccount = it }
        }

        override suspend fun signUp(name: String, email: String, password: String) = signIn(email, password)

        override suspend fun signOut() {
            currentAccount = null
        }
    }

    private class FakeRepository : ISessionRepository {
        val admins = mutableSetOf<String>()
        val savedUsers = mutableListOf<ClientUserModel>()
        var failReads = false
        var slotTaken = false

        override suspend fun isAdmin(uid: String): Boolean {
            if (failReads) error("sin conexión")
            return uid in admins
        }

        override suspend fun findClient(email: String): ClientUserModel? {
            if (failReads) error("sin conexión")
            return savedUsers.lastOrNull { it.email == email }
        }

        override suspend fun insertUser(user: ClientUserModel): Long {
            savedUsers += user
            return user.id
        }

        override suspend fun updateUser(user: ClientUserModel) {
            insertUser(user)
        }

        override suspend fun bookAppointment(appointment: AppointmentModel, durationMinutes: Int): Long {
            if (slotTaken) throw SlotUnavailableException()
            return 1
        }

        override val allServices: Flow<List<ServiceModel>> = flowOf(emptyList())
        override val activeServices: Flow<List<ServiceModel>> = flowOf(emptyList())
        override val allAppointments: Flow<List<AppointmentModel>> = flowOf(emptyList())
        override val allBlocks: Flow<List<AvailabilityBlockModel>> = flowOf(emptyList())
        override val allClients: Flow<List<ClientUserModel>> = flowOf(emptyList())
        override fun appointmentsForClient(email: String) = allAppointments
        override fun occupiedSlots(date: String): Flow<Set<String>> = flowOf(emptySet())
        override fun notificationsFor(recipient: String): Flow<List<NotificationModel>> = flowOf(emptyList())
        override suspend fun insertService(service: ServiceModel) = service.id
        override suspend fun updateService(service: ServiceModel) = Unit
        override suspend fun deleteService(service: ServiceModel) = Unit
        override suspend fun updateAppointmentStatus(id: Long, status: String, byAdmin: Boolean) = Unit
        override suspend fun insertBlock(block: AvailabilityBlockModel) = block.id
        override suspend fun deleteBlock(block: AvailabilityBlockModel) = Unit
        override suspend fun insertNotification(notification: NotificationModel, recipient: String) = 1L
        override suspend fun markAllNotificationsAsRead(recipient: String) = Unit
    }
}
