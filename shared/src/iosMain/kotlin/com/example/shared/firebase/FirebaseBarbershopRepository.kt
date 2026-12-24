package com.example.shared.firebase

import com.example.shared.currentTimeMillis
import com.example.shared.logic.BarbershopCoreLogic
import com.example.shared.model.AppointmentModel
import com.example.shared.model.AvailabilityBlockModel
import com.example.shared.model.ClientUserModel
import com.example.shared.model.NotificationModel
import com.example.shared.model.ServiceModel
import com.example.shared.repository.ADMIN_RECIPIENT
import com.example.shared.repository.ISessionRepository
import com.example.shared.repository.SlotUnavailableException
import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.firestore.DocumentSnapshot
import dev.gitlive.firebase.firestore.FirebaseFirestore
import dev.gitlive.firebase.firestore.Query
import dev.gitlive.firebase.firestore.Source
import dev.gitlive.firebase.firestore.Transaction
import dev.gitlive.firebase.firestore.firestore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlin.random.Random

/**
 * Mismas colecciones y formato que BarbershopRepository en Android: si cambia uno, cambia el otro.
 * Las reglas de acceso están en firestore.rules.
 */
class FirebaseBarbershopRepository(
    private val firestore: FirebaseFirestore = Firebase.firestore
) : ISessionRepository {

    private val services = firestore.collection("services")
    private val appointments = firestore.collection("appointments")
    private val availability = firestore.collection("availability")
    private val clients = firestore.collection("clients")
    private val notifications = firestore.collection("notifications")

    // Un documento por hueco ocupado ("2026-12-24_10:30"), sin datos personales
    private val slots = firestore.collection("slots")

    // admins/{uid} solo se crea desde la consola de Firebase
    private val admins = firestore.collection("admins")

    override suspend fun isAdmin(uid: String): Boolean = admins.document(uid).get().exists

    // --- Servicios ---
    override val allServices: Flow<List<ServiceModel>> =
        services.observe { toService() }.map { list -> list.sortedBy { it.id } }

    override val activeServices: Flow<List<ServiceModel>> =
        allServices.map { list -> list.filter { it.isActive } }

    override suspend fun insertService(service: ServiceModel): Long {
        val id = if (service.id > 0) service.id else newId()
        services.document(id.toString()).set(
            mapOf(
                "id" to id,
                "name" to service.name,
                "category" to service.category,
                "price" to service.price,
                "durationMinutes" to service.durationMinutes,
                "description" to service.description,
                "iconName" to service.iconName,
                "isActive" to service.isActive
            ),
            merge = true
        )
        return id
    }

    override suspend fun updateService(service: ServiceModel) {
        insertService(service)
    }

    override suspend fun deleteService(service: ServiceModel) = services.document(service.id.toString()).delete()

    // --- Citas ---
    override val allAppointments: Flow<List<AppointmentModel>> = appointments.observeAppointments()

    override fun appointmentsForClient(email: String): Flow<List<AppointmentModel>> =
        appointments.where { "clientEmail" equalTo normalizeEmail(email) }.observeAppointments()

    private fun Query.observeAppointments() = observe { toAppointment() }.map { list ->
        list.sortedWith(compareBy<AppointmentModel> { it.date }.thenBy { it.timeSlot })
    }

    override fun occupiedSlots(date: String): Flow<Set<String>> =
        slots.where { "date" equalTo date }.observe { read<String>("time") }.map { it.toSet() }

    override suspend fun bookAppointment(appointment: AppointmentModel, durationMinutes: Int): Long {
        // Los bloqueos no se pueden consultar dentro de la transacción: se leen justo antes del servidor
        val dayBlocks = availability.where { "date" equalTo appointment.date }
            .get(Source.SERVER).documents.mapNotNull { it.toBlock() }
        if (BarbershopCoreLogic.findOverlappingBlock(appointment.timeSlot, durationMinutes, dayBlocks) != null) {
            throw SlotUnavailableException()
        }
        val slotIds = BarbershopCoreLogic.slotsCoveredBy(appointment.timeSlot, durationMinutes)
            .map { "${appointment.date}_$it" }
        if (slotIds.isEmpty()) throw SlotUnavailableException()

        val id = newId()
        val clientEmail = normalizeEmail(appointment.clientEmail)
        transaction {
            requireFreeSlots(slotIds, id)
            set(
                appointments.document(id.toString()),
                mapOf(
                    "id" to id,
                    "clientName" to appointment.clientName,
                    "clientEmail" to clientEmail,
                    "clientPhone" to appointment.clientPhone,
                    "barberName" to appointment.barberName,
                    "serviceId" to appointment.serviceId,
                    "serviceName" to appointment.serviceName,
                    "servicePrice" to appointment.servicePrice,
                    "date" to appointment.date,
                    "timeSlot" to appointment.timeSlot,
                    "status" to appointment.status,
                    "notes" to appointment.notes,
                    "createdAt" to currentTimeMillis(),
                    "slotIds" to slotIds
                )
            )
            takeSlots(slotIds, id)
            putNotification(
                NotificationModel(
                    title = "Reserva Confirmada ✂️",
                    message = "Tu cita para ${appointment.serviceName} es el ${appointment.date} a las ${appointment.timeSlot}.",
                    appointmentId = id,
                    type = "BOOKING"
                ),
                recipient = clientEmail
            )
            putNotification(
                NotificationModel(
                    title = "Nueva Reserva Recibida 📅",
                    message = "${appointment.clientName} ha reservado ${appointment.serviceName} el ${appointment.date} a las ${appointment.timeSlot}.",
                    appointmentId = id,
                    type = "BOOKING"
                ),
                recipient = ADMIN_RECIPIENT
            )
        }
        return id
    }

    override suspend fun updateAppointmentStatus(id: Long, status: String, byAdmin: Boolean) {
        val appointmentRef = appointments.document(id.toString())
        transaction {
            val doc = get(appointmentRef)
            val appointment = doc.toAppointment() ?: error("La cita $id no existe")
            val slotIds = doc.read<List<String>>("slotIds").orEmpty()
            val wasCancelled = appointment.status == "CANCELLED"

            if (status == "CANCELLED") {
                // Las lecturas de una transacción van siempre antes que las escrituras
                val ownSlots = slotIds.map { get(slots.document(it)) }
                    .filter { it.exists && it.read<Long>("appointmentId") == id }
                update(appointmentRef, "status" to status)
                ownSlots.forEach { delete(it.reference) }
            } else {
                if (wasCancelled) requireFreeSlots(slotIds, id)
                update(appointmentRef, "status" to status)
                if (wasCancelled) takeSlots(slotIds, id)
            }

            val recipient = if (byAdmin) normalizeEmail(appointment.clientEmail) else ADMIN_RECIPIENT
            if (recipient.isNotBlank()) {
                putNotification(statusNotification(appointment, status, byAdmin), recipient)
            }
        }
    }

    private fun statusNotification(appointment: AppointmentModel, status: String, byAdmin: Boolean): NotificationModel {
        val whenText = "${appointment.date} a las ${appointment.timeSlot}"
        val (title, message, type) = when {
            !byAdmin -> Triple(
                "Cita Cancelada por el Cliente ❌",
                "${appointment.clientName} ha cancelado su cita del $whenText.",
                "CANCELLATION"
            )
            status == "CONFIRMED" -> Triple(
                "¡Cita Confirmada por ManFar! ✅",
                "Tu cita el $whenText ha sido confirmada.",
                "CONFIRMATION"
            )
            status == "COMPLETED" -> Triple(
                "¡Cita Completada! ⭐",
                "Gracias por tu visita a ManFar Barbershop. ¡Esperamos verte pronto!",
                "SYSTEM"
            )
            status == "CANCELLED" -> Triple(
                "Cita Cancelada ❌",
                "La cita programada para el $whenText ha sido cancelada.",
                "CANCELLATION"
            )
            else -> Triple("Actualización de Cita 🔔", "Estado de tu cita: $status", "SYSTEM")
        }
        return NotificationModel(title = title, message = message, appointmentId = appointment.id, type = type)
    }

    /**
     * En iOS, una excepción que sale del bloque de la transacción cierra la app. Se captura dentro y
     * se relanza al terminar: [block] lee antes de escribir, así que no queda nada a medias.
     */
    private suspend fun transaction(block: suspend Transaction.() -> Unit) {
        var failure: Throwable? = null
        firestore.runTransaction {
            failure = null // Firestore puede repetir el bloque
            try {
                block()
            } catch (e: Throwable) {
                failure = e
            }
            true
        }
        failure?.let { throw it }
    }

    private suspend fun Transaction.requireFreeSlots(slotIds: List<String>, appointmentId: Long) {
        val taken = slotIds.any { slotId ->
            val doc = get(slots.document(slotId))
            doc.exists && doc.read<Long>("appointmentId") != appointmentId
        }
        if (taken) throw SlotUnavailableException()
    }

    private fun Transaction.takeSlots(slotIds: List<String>, appointmentId: Long) {
        slotIds.forEach { slotId ->
            set(
                slots.document(slotId),
                mapOf(
                    "date" to slotId.substringBefore("_"),
                    "time" to slotId.substringAfter("_"),
                    "appointmentId" to appointmentId
                )
            )
        }
    }

    // --- Bloqueos ---
    override val allBlocks: Flow<List<AvailabilityBlockModel>> =
        availability.observe { toBlock() }.map { list -> list.sortedBy { it.date } }

    override suspend fun insertBlock(block: AvailabilityBlockModel): Long {
        val id = if (block.id > 0) block.id else newId()
        availability.document(id.toString()).set(
            mapOf(
                "id" to id,
                "blockType" to block.blockType,
                "date" to block.date,
                "startTime" to block.startTime,
                "endTime" to block.endTime,
                "reason" to block.reason
            ),
            merge = true
        )
        return id
    }

    override suspend fun deleteBlock(block: AvailabilityBlockModel) =
        availability.document(block.id.toString()).delete()

    // --- Clientes ---
    override val allClients: Flow<List<ClientUserModel>> =
        clients.observe { toClient() }.map { list -> list.sortedBy { it.name } }

    override suspend fun findClient(email: String): ClientUserModel? {
        val byId = clients.document(emailToDocId(email)).get()
        val doc = if (byId.exists) {
            byId
        } else {
            clients.where { "email" equalTo normalizeEmail(email) }.limit(1).get().documents.firstOrNull()
        }
        return doc?.toClient()
    }

    override suspend fun insertUser(user: ClientUserModel): Long {
        val id = if (user.id > 0) user.id else newId()
        // El rol no se guarda aquí: depende únicamente de admins/{uid}
        clients.document(emailToDocId(user.email)).set(
            mapOf(
                "id" to id,
                "name" to user.name,
                "email" to normalizeEmail(user.email),
                "phone" to user.phone,
                "preferredBarber" to user.preferredBarber,
                "avatarInitials" to user.avatarInitials.ifBlank { initialsOf(user.name) },
                "notes" to user.notes,
                "createdAt" to (if (user.createdAt > 0) user.createdAt else currentTimeMillis())
            ),
            merge = true
        )
        return id
    }

    override suspend fun updateUser(user: ClientUserModel) {
        insertUser(user)
    }

    // --- Avisos ---
    override fun notificationsFor(recipient: String): Flow<List<NotificationModel>> =
        // Se ordena aquí para no necesitar un índice compuesto en Firestore
        notifications.where { "recipient" equalTo recipient }.observe { toNotification() }
            .map { list -> list.sortedByDescending { it.timestamp } }

    override suspend fun insertNotification(notification: NotificationModel, recipient: String): Long {
        val id = newId()
        notifications.document(id.toString()).set(notificationData(id, notification, recipient))
        return id
    }

    override suspend fun markAllNotificationsAsRead(recipient: String) {
        notifications.where { "recipient" equalTo recipient }.get().documents
            .filter { it.read<Boolean>("isRead") != true }
            .forEach { it.reference.update("isRead" to true) }
    }

    private fun Transaction.putNotification(notification: NotificationModel, recipient: String) {
        val id = newId()
        set(notifications.document(id.toString()), notificationData(id, notification, recipient))
    }

    private fun notificationData(id: Long, notification: NotificationModel, recipient: String): Map<String, Any> =
        buildMap {
            put("id", id)
            put("recipient", recipient)
            put("title", notification.title)
            put("message", notification.message)
            put("timestamp", currentTimeMillis())
            put("isRead", notification.isRead)
            put("type", notification.type)
            notification.appointmentId?.let { put("appointmentId", it) }
        }

    // --- Lectura de documentos ---
    private fun <T : Any> Query.observe(parse: DocumentSnapshot.() -> T?): Flow<List<T>> =
        snapshots.map { snapshot -> snapshot.documents.mapNotNull { it.parse() } }
            .retryWhen { error, _ ->
                println("ManFar: error de lectura en Firestore: $error")
                delay(RETRY_DELAY_MILLIS)
                true
            }

    /** Valor del campo, o null si falta o es de otro tipo. */
    private inline fun <reified T : Any> DocumentSnapshot.read(field: String): T? =
        if (!contains(field)) null else runCatching { get<T?>(field) }.getOrNull()

    private fun DocumentSnapshot.numericId(): Long = read<Long>("id") ?: id.toLongOrNull() ?: 0L

    private fun DocumentSnapshot.toService(): ServiceModel? {
        return ServiceModel(
            id = numericId(),
            name = read<String>("name") ?: return null,
            category = read<String>("category") ?: "Cabello",
            price = read<Double>("price") ?: 0.0,
            durationMinutes = read<Int>("durationMinutes") ?: 30,
            description = read<String>("description").orEmpty(),
            iconName = read<String>("iconName") ?: "content_cut",
            isActive = read<Boolean>("isActive") ?: true
        )
    }

    private fun DocumentSnapshot.toAppointment(): AppointmentModel? {
        return AppointmentModel(
            id = numericId(),
            clientName = read<String>("clientName") ?: return null,
            clientEmail = read<String>("clientEmail").orEmpty(),
            clientPhone = read<String>("clientPhone").orEmpty(),
            barberName = read<String>("barberName") ?: "Manuel",
            serviceId = read<Long>("serviceId") ?: 1L,
            serviceName = read<String>("serviceName") ?: "Servicio",
            servicePrice = read<Double>("servicePrice") ?: 0.0,
            date = read<String>("date").orEmpty(),
            timeSlot = read<String>("timeSlot").orEmpty(),
            status = read<String>("status") ?: "CONFIRMED",
            notes = read<String>("notes").orEmpty(),
            createdAt = read<Long>("createdAt") ?: 0L
        )
    }

    private fun DocumentSnapshot.toBlock(): AvailabilityBlockModel? {
        return AvailabilityBlockModel(
            id = numericId(),
            blockType = read<String>("blockType") ?: "TIME_RANGE",
            date = read<String>("date") ?: return null,
            startTime = read<String>("startTime").orEmpty(),
            endTime = read<String>("endTime").orEmpty(),
            reason = read<String>("reason") ?: "Bloqueado"
        )
    }

    private fun DocumentSnapshot.toClient(): ClientUserModel {
        val email = read<String>("email") ?: read<String>("mail") ?: id
        val name = read<String>("name")
            ?: read<String>("displayName")
            ?: read<String>("fullName")
            ?: email.substringBefore("@")
        return ClientUserModel(
            // La lista de clientes necesita ids distintos aunque el documento no traiga uno
            id = read<Long>("id") ?: id.hashCode().toLong(),
            name = name,
            email = email,
            phone = read<String>("phone") ?: read<String>("phoneNumber").orEmpty(),
            role = "CLIENT", // El rol de administrador solo depende de admins/{uid}
            preferredBarber = read<String>("preferredBarber") ?: "Manuel",
            avatarInitials = read<String>("avatarInitials") ?: initialsOf(name),
            notes = read<String>("notes").orEmpty(),
            createdAt = read<Long>("createdAt") ?: 0L
        )
    }

    private fun DocumentSnapshot.toNotification(): NotificationModel? {
        return NotificationModel(
            id = numericId(),
            title = read<String>("title") ?: return null,
            message = read<String>("message").orEmpty(),
            timestamp = read<Long>("timestamp") ?: 0L,
            isRead = read<Boolean>("isRead") ?: false,
            appointmentId = read<Long>("appointmentId"),
            type = read<String>("type") ?: "SYSTEM"
        )
    }

    private fun normalizeEmail(email: String): String = email.trim().lowercase()

    private fun emailToDocId(email: String): String =
        normalizeEmail(email).replace(".", "_").replace("@", "_at_")

    /** Id ordenado por fecha y sin colisiones entre altas del mismo milisegundo. */
    private fun newId(): Long = currentTimeMillis() * 1000 + Random.nextLong(1000)

    private fun initialsOf(name: String): String =
        name.trim().split(" ").filter { it.isNotBlank() }.take(2)
            .joinToString("") { it.first().uppercase() }
            .ifEmpty { "MF" }

    private companion object {
        const val RETRY_DELAY_MILLIS = 5_000L
    }
}
