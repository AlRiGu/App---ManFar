package com.example.shared.repository

import com.example.shared.model.AppointmentModel
import com.example.shared.model.AvailabilityBlockModel
import com.example.shared.model.ClientUserModel
import com.example.shared.model.NotificationModel
import com.example.shared.model.ServiceModel
import kotlinx.coroutines.flow.Flow

/** El horario elegido se ha ocupado o bloqueado mientras se reservaba. */
class SlotUnavailableException : Exception("Ese horario ya no está disponible.")

interface IBarbershopRepository {
    val allServices: Flow<List<ServiceModel>>
    val activeServices: Flow<List<ServiceModel>>
    val allAppointments: Flow<List<AppointmentModel>>
    val allBlocks: Flow<List<AvailabilityBlockModel>>
    val allClients: Flow<List<ClientUserModel>>

    /** Citas de un único cliente. */
    fun appointmentsForClient(email: String): Flow<List<AppointmentModel>>

    /** Horas ocupadas de un día, sin datos personales. */
    fun occupiedSlots(date: String): Flow<Set<String>>

    /** Notificaciones de un destinatario: el email del cliente o "ADMIN". */
    fun notificationsFor(recipient: String): Flow<List<NotificationModel>>

    suspend fun insertService(service: ServiceModel): Long
    suspend fun updateService(service: ServiceModel)
    suspend fun deleteService(service: ServiceModel)

    /** Reserva de forma atómica; lanza [SlotUnavailableException] si el horario ya no está libre. */
    suspend fun bookAppointment(appointment: AppointmentModel, durationMinutes: Int): Long
    suspend fun updateAppointmentStatus(id: Long, status: String, byAdmin: Boolean)

    suspend fun insertBlock(block: AvailabilityBlockModel): Long
    suspend fun deleteBlock(block: AvailabilityBlockModel)

    suspend fun insertUser(user: ClientUserModel): Long
    suspend fun updateUser(user: ClientUserModel)

    suspend fun insertNotification(notification: NotificationModel, recipient: String): Long
    suspend fun markAllNotificationsAsRead(recipient: String)
}
