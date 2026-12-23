package com.example.data.repository

import android.database.SQLException
import android.util.Log
import com.example.data.local.dao.BarbershopDao
import com.example.data.local.entity.AppointmentEntity
import com.example.data.local.entity.AvailabilityBlockEntity
import com.example.data.local.entity.ClientUserEntity
import com.example.data.local.entity.ServiceEntity
import com.example.data.mapper.toEntity
import com.example.data.mapper.toModel
import com.example.shared.logic.BarbershopCoreLogic
import com.example.shared.model.AppointmentModel
import com.example.shared.model.AvailabilityBlockModel
import com.example.shared.model.ClientUserModel
import com.example.shared.model.NotificationModel
import com.example.shared.model.ServiceModel
import com.example.shared.repository.IBarbershopRepository
import com.example.shared.repository.SlotUnavailableException
import com.example.shared.util.todayIso
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlin.random.Random

class BarbershopRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val dao: BarbershopDao? = null
) : IBarbershopRepository {

    private val servicesCollection = firestore.collection("services")
    private val appointmentsCollection = firestore.collection("appointments")
    private val availabilityCollection = firestore.collection("availability")
    private val clientsCollection = firestore.collection("clients")
    private val notificationsCollection = firestore.collection("notifications")

    // Horas ocupadas, sin datos personales. Un documento por hueco ("2026-12-24_10:30"):
    // si ya existe, el hueco está cogido.
    private val slotsCollection = firestore.collection("slots")

    // La existencia de admins/{uid} concede el rol. Solo se crea desde la consola de Firebase.
    private val adminsCollection = firestore.collection("admins")

    suspend fun isAdmin(uid: String): Boolean = adminsCollection.document(uid).get().await().exists()

    // ==========================================
    // 1. SERVICES (Firestore collection: services)
    // ==========================================
    override val allServices: Flow<List<ServiceModel>> = callbackFlow {
        val registration = servicesCollection.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w(TAG, "Error de lectura en Firestore", error)
                return@addSnapshotListener
            }
            if (snapshot != null) {
                val list = snapshot.documents.mapNotNull { docToServiceModel(it) }
                    .sortedBy { it.id }
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        dao?.insertServices(list.map { it.toEntity() })
                    } catch (_: Exception) {}
                }
                trySend(list)
            }
        }
        awaitClose { registration.remove() }
    }

    override val activeServices: Flow<List<ServiceModel>> = allServices.map { list ->
        list.filter { it.isActive }
    }

    val allServicesEntities: Flow<List<ServiceEntity>> = allServices.map { list ->
        list.map { it.toEntity() }
    }

    val activeServicesEntities: Flow<List<ServiceEntity>> = activeServices.map { list ->
        list.map { it.toEntity() }
    }

    override suspend fun insertService(service: ServiceModel): Long {
        val id = if (service.id > 0) service.id else newId()
        val data = mapOf(
            "id" to id,
            "name" to service.name,
            "category" to service.category,
            "price" to service.price,
            "durationMinutes" to service.durationMinutes,
            "description" to service.description,
            "iconName" to service.iconName,
            "isActive" to service.isActive
        )
        servicesCollection.document(id.toString()).set(data, SetOptions.merge()).await()
        return id
    }

    override suspend fun updateService(service: ServiceModel) {
        val id = service.id
        val data = mapOf(
            "id" to id,
            "name" to service.name,
            "category" to service.category,
            "price" to service.price,
            "durationMinutes" to service.durationMinutes,
            "description" to service.description,
            "iconName" to service.iconName,
            "isActive" to service.isActive
        )
        servicesCollection.document(id.toString()).set(data, SetOptions.merge()).await()
    }

    override suspend fun deleteService(service: ServiceModel) {
        servicesCollection.document(service.id.toString()).delete().await()
    }

    suspend fun insertService(service: ServiceEntity): Long = insertService(service.toModel())
    suspend fun updateService(service: ServiceEntity) = updateService(service.toModel())
    suspend fun deleteService(service: ServiceEntity) = deleteService(service.toModel())
    suspend fun deleteServiceById(id: Long) {
        servicesCollection.document(id.toString()).delete().await()
    }

    // ==========================================
    // 2. APPOINTMENTS (Firestore collection: appointments)
    // ==========================================
    override val allAppointments: Flow<List<AppointmentModel>> = appointmentsFlow(appointmentsCollection)

    override fun appointmentsForClient(email: String): Flow<List<AppointmentModel>> =
        appointmentsFlow(appointmentsCollection.whereEqualTo("clientEmail", normalizeEmail(email)))

    private fun appointmentsFlow(query: Query): Flow<List<AppointmentModel>> = callbackFlow {
        val registration = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w(TAG, "Error al leer citas", error)
                return@addSnapshotListener
            }
            if (snapshot != null) {
                val list = snapshot.documents.mapNotNull { docToAppointmentModel(it) }
                    .sortedWith(compareBy<AppointmentModel> { it.date }.thenBy { it.timeSlot })
                trySend(list)
            }
        }
        awaitClose { registration.remove() }
    }

    override fun occupiedSlots(date: String): Flow<Set<String>> = callbackFlow {
        val registration = slotsCollection.whereEqualTo("date", date).addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w(TAG, "Error al leer horarios ocupados", error)
                return@addSnapshotListener
            }
            if (snapshot != null) {
                trySend(snapshot.documents.mapNotNull { it.getString("time") }.toSet())
            }
        }
        awaitClose { registration.remove() }
    }

    val allAppointmentsEntities: Flow<List<AppointmentEntity>> = allAppointments.map { list ->
        list.map { it.toEntity() }
    }

    override suspend fun bookAppointment(appointment: AppointmentModel, durationMinutes: Int): Long {
        // Los bloqueos no se pueden consultar dentro de la transacción: se leen justo antes del servidor
        val dayBlocks = availabilityCollection.whereEqualTo("date", appointment.date)
            .get(Source.SERVER).await()
            .documents.mapNotNull { docToAvailabilityBlockModel(it) }
        if (BarbershopCoreLogic.findOverlappingBlock(appointment.timeSlot, durationMinutes, dayBlocks) != null) {
            throw SlotUnavailableException()
        }

        val id = newId()
        val clientEmail = normalizeEmail(appointment.clientEmail)
        val times = BarbershopCoreLogic.slotsCoveredBy(appointment.timeSlot, durationMinutes)
        if (times.isEmpty()) throw SlotUnavailableException()
        val slotIds = times.map { slotId(appointment.date, it) }
        val data = mapOf(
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
            "createdAt" to System.currentTimeMillis(),
            "slotIds" to slotIds
        )

        runTransaction { tx ->
            requireFreeSlots(tx, slotIds, id)
            tx.set(appointmentsCollection.document(id.toString()), data)
            takeSlots(tx, slotIds, id)
            putNotification(
                tx,
                NotificationModel(
                    title = "Reserva Confirmada ✂️",
                    message = "Tu cita para ${appointment.serviceName} es el ${appointment.date} a las ${appointment.timeSlot}.",
                    appointmentId = id,
                    type = "BOOKING"
                ),
                recipient = clientEmail
            )
            putNotification(
                tx,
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

    suspend fun bookAppointment(appointment: AppointmentEntity, durationMinutes: Int): Long =
        bookAppointment(appointment.toModel(), durationMinutes)

    override suspend fun updateAppointmentStatus(id: Long, status: String, byAdmin: Boolean) {
        val appointmentRef = appointmentsCollection.document(id.toString())
        runTransaction { tx ->
            val doc = tx.get(appointmentRef)
            val date = doc.getString("date").orEmpty()
            val time = doc.getString("timeSlot").orEmpty()
            val slotIds = slotIdsOf(doc)
            val wasCancelled = doc.getString("status") == "CANCELLED"

            if (status == "CANCELLED") {
                // Las lecturas de una transacción van siempre antes que las escrituras
                val ownSlots = slotIds.map { tx.get(slotsCollection.document(it)) }
                    .filter { it.getLong("appointmentId") == id }
                tx.update(appointmentRef, "status", status)
                ownSlots.forEach { tx.delete(it.reference) }
            } else {
                if (wasCancelled) requireFreeSlots(tx, slotIds, id)
                tx.update(appointmentRef, "status", status)
                if (wasCancelled) takeSlots(tx, slotIds, id)
            }

            val clientName = doc.getString("clientName").orEmpty()
            val notification = if (byAdmin) {
                NotificationModel(
                    title = when (status) {
                        "CONFIRMED" -> "¡Cita Confirmada por ManFar! ✅"
                        "COMPLETED" -> "¡Cita Completada! ⭐"
                        "CANCELLED" -> "Cita Cancelada ❌"
                        else -> "Actualización de Cita 🔔"
                    },
                    message = when (status) {
                        "CONFIRMED" -> "Tu cita el $date a las $time ha sido confirmada."
                        "COMPLETED" -> "Gracias por tu visita a ManFar Barbershop. ¡Esperamos verte pronto!"
                        "CANCELLED" -> "La cita programada para el $date a las $time ha sido cancelada."
                        else -> "Estado de tu cita: $status"
                    },
                    appointmentId = id,
                    type = when (status) {
                        "CONFIRMED" -> "CONFIRMATION"
                        "CANCELLED" -> "CANCELLATION"
                        else -> "SYSTEM"
                    }
                )
            } else {
                NotificationModel(
                    title = "Cita Cancelada por el Cliente ❌",
                    message = "$clientName ha cancelado su cita del $date a las $time.",
                    appointmentId = id,
                    type = "CANCELLATION"
                )
            }
            val recipient = if (byAdmin) normalizeEmail(doc.getString("clientEmail").orEmpty()) else ADMIN_RECIPIENT
            if (recipient.isNotBlank()) putNotification(tx, notification, recipient)
        }
    }

    /**
     * Marca como ocupados los huecos de las citas futuras creadas por versiones anteriores,
     * que no tienen "slotIds". Solo la puede ejecutar un administrador.
     */
    suspend fun reserveSlotsForLegacyAppointments() {
        val durations = servicesCollection.get().await().documents
            .mapNotNull { docToServiceModel(it) }
            .associate { it.id to it.durationMinutes }
        val pending = appointmentsCollection.whereGreaterThanOrEqualTo("date", todayIso()).get().await()
            .documents
            .filter { it.get("slotIds") == null && it.getString("status") != "CANCELLED" }

        for (doc in pending) {
            val appointment = docToAppointmentModel(doc) ?: continue
            val duration = durations[appointment.serviceId] ?: BarbershopCoreLogic.SLOT_LENGTH_MINUTES
            val slotIds = BarbershopCoreLogic.slotsCoveredBy(appointment.timeSlot, duration)
                .map { slotId(appointment.date, it) }
            runTransaction { tx ->
                val free = slotIds.filter { !tx.get(slotsCollection.document(it)).exists() }
                tx.update(doc.reference, "slotIds", slotIds)
                takeSlots(tx, free, appointment.id)
            }
        }
    }

    private suspend fun runTransaction(block: (Transaction) -> Unit) {
        try {
            firestore.runTransaction { tx -> block(tx) }.await()
        } catch (e: Exception) {
            // Firestore puede envolver la excepción lanzada dentro de la transacción
            throw generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is SlotUnavailableException } ?: e
        }
    }

    private fun requireFreeSlots(tx: Transaction, slotIds: List<String>, appointmentId: Long) {
        val taken = slotIds.any { slot ->
            val doc = tx.get(slotsCollection.document(slot))
            doc.exists() && doc.getLong("appointmentId") != appointmentId
        }
        if (taken) throw SlotUnavailableException()
    }

    private fun takeSlots(tx: Transaction, slotIds: List<String>, appointmentId: Long) {
        slotIds.forEach { slot ->
            tx.set(
                slotsCollection.document(slot),
                mapOf(
                    "date" to slot.substringBefore("_"),
                    "time" to slot.substringAfter("_"),
                    "appointmentId" to appointmentId
                )
            )
        }
    }

    private fun slotId(date: String, time: String) = "${date}_$time"

    private fun slotIdsOf(doc: DocumentSnapshot): List<String> =
        (doc.get("slotIds") as? List<*>)?.filterIsInstance<String>().orEmpty()

    // ==========================================
    // 3. AVAILABILITY BLOCKS (Firestore collection: availability)
    // ==========================================
    override val allBlocks: Flow<List<AvailabilityBlockModel>> = callbackFlow {
        val registration = availabilityCollection.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w(TAG, "Error de lectura en Firestore", error)
                return@addSnapshotListener
            }
            if (snapshot != null) {
                val list = snapshot.documents.mapNotNull { docToAvailabilityBlockModel(it) }
                    .sortedBy { it.date }
                trySend(list)
            }
        }
        awaitClose { registration.remove() }
    }

    val allBlocksEntities: Flow<List<AvailabilityBlockEntity>> = allBlocks.map { list ->
        list.map { it.toEntity() }
    }

    override suspend fun insertBlock(block: AvailabilityBlockModel): Long {
        val id = if (block.id > 0) block.id else newId()
        val data = mapOf(
            "id" to id,
            "blockType" to block.blockType,
            "date" to block.date,
            "startTime" to block.startTime,
            "endTime" to block.endTime,
            "reason" to block.reason
        )
        availabilityCollection.document(id.toString()).set(data, SetOptions.merge()).await()
        return id
    }

    override suspend fun deleteBlock(block: AvailabilityBlockModel) {
        availabilityCollection.document(block.id.toString()).delete().await()
    }

    suspend fun insertBlock(block: AvailabilityBlockEntity): Long = insertBlock(block.toModel())
    suspend fun deleteBlock(block: AvailabilityBlockEntity) = deleteBlock(block.toModel())
    suspend fun deleteBlockById(id: Long) {
        availabilityCollection.document(id.toString()).delete().await()
    }

    // ==========================================
    // 4. CLIENTS / USERS (Firestore collection: clients)
    // ==========================================
    override val allClients: Flow<List<ClientUserModel>> = callbackFlow {
        val registration = clientsCollection.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w(TAG, "Error de lectura en Firestore", error)
                return@addSnapshotListener
            }
            if (snapshot != null) {
                val list = snapshot.documents.mapNotNull { docToClientUserModel(it) }
                    .sortedBy { it.name }
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        dao?.insertUsers(list.map { it.toEntity() })
                    } catch (_: Exception) {}
                }
                trySend(list)
            }
        }
        awaitClose { registration.remove() }
    }

    val allClientsEntities: Flow<List<ClientUserEntity>> = allClients.map { list ->
        list.map { it.toEntity() }
    }

    /**
     * Perfil guardado del cliente, o null si no existe. Sin conexión usa la copia local y,
     * si tampoco la hay, propaga el error para no confundir "no existe" con "no se pudo leer".
     */
    suspend fun getUserByEmail(email: String): ClientUserEntity? {
        val normalizedEmail = normalizeEmail(email)
        try {
            val byId = clientsCollection.document(emailToDocId(normalizedEmail)).get().await()
            val doc = if (byId.exists()) {
                byId
            } else {
                clientsCollection.whereEqualTo("email", normalizedEmail).limit(1).get().await()
                    .documents.firstOrNull()
            }
            val entity = doc?.let { docToClientUserModel(it) }?.toEntity() ?: return null
            cacheUser(entity)
            return entity
        } catch (e: FirebaseFirestoreException) {
            return dao?.getUserByEmail(normalizedEmail) ?: throw e
        }
    }

    private suspend fun cacheUser(user: ClientUserEntity) {
        try {
            dao?.insertUser(user)
        } catch (e: SQLException) {
            Log.w(TAG, "No se pudo guardar el perfil en local", e)
        }
    }

    override suspend fun insertUser(user: ClientUserModel): Long {
        val id = if (user.id > 0) user.id else newId()
        // El rol no se guarda aquí: depende únicamente de admins/{uid}
        val data = mapOf(
            "id" to id,
            "name" to user.name,
            "email" to normalizeEmail(user.email),
            "phone" to user.phone,
            "preferredBarber" to user.preferredBarber,
            "avatarInitials" to (user.avatarInitials.ifBlank { getInitials(user.name) }),
            "notes" to user.notes,
            "createdAt" to (if (user.createdAt > 0) user.createdAt else System.currentTimeMillis())
        )
        clientsCollection.document(emailToDocId(user.email)).set(data, SetOptions.merge()).await()
        cacheUser(user.copy(id = id).toEntity())
        return id
    }

    override suspend fun updateUser(user: ClientUserModel) {
        insertUser(user)
    }

    suspend fun insertUser(user: ClientUserEntity): Long = insertUser(user.toModel())
    suspend fun updateUser(user: ClientUserEntity) = updateUser(user.toModel())

    // ==========================================
    // 5. NOTIFICATIONS (Firestore collection: notifications)
    // ==========================================
    override fun notificationsFor(recipient: String): Flow<List<NotificationModel>> = callbackFlow {
        val registration = notificationsCollection
            .whereEqualTo("recipient", recipient)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Error al leer notificaciones", error)
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    // Se ordena aquí para no necesitar un índice compuesto en Firestore
                    trySend(
                        snapshot.documents.mapNotNull { docToNotificationModel(it) }
                            .sortedByDescending { it.timestamp }
                    )
                }
            }
        awaitClose { registration.remove() }
    }

    private fun notificationData(id: Long, notification: NotificationModel, recipient: String): Map<String, Any> {
        val data = mutableMapOf<String, Any>(
            "id" to id,
            "recipient" to recipient,
            "title" to notification.title,
            "message" to notification.message,
            "timestamp" to System.currentTimeMillis(),
            "isRead" to notification.isRead,
            "type" to notification.type
        )
        notification.appointmentId?.let { data["appointmentId"] = it }
        return data
    }

    private fun putNotification(tx: Transaction, notification: NotificationModel, recipient: String) {
        val id = newId()
        tx.set(notificationsCollection.document(id.toString()), notificationData(id, notification, recipient))
    }

    override suspend fun insertNotification(notification: NotificationModel, recipient: String): Long {
        val id = newId()
        notificationsCollection.document(id.toString())
            .set(notificationData(id, notification, recipient)).await()
        return id
    }

    override suspend fun markAllNotificationsAsRead(recipient: String) {
        val snapshot = notificationsCollection.whereEqualTo("recipient", recipient).get().await()
        for (doc in snapshot.documents.filter { it.getBoolean("isRead") != true }) {
            doc.reference.update("isRead", true).await()
        }
    }

    suspend fun deleteNotificationById(id: Long) {
        notificationsCollection.document(id.toString()).delete().await()
    }

    // ==========================================
    // DOCUMENT PARSERS & HELPERS
    // ==========================================
    private fun docToServiceModel(doc: DocumentSnapshot): ServiceModel? {
        val name = doc.getString("name") ?: return null
        val id = doc.getLong("id") ?: doc.id.toLongOrNull() ?: 0L
        val category = doc.getString("category") ?: "Cabello"
        val price = doc.getDouble("price") ?: (doc.getLong("price")?.toDouble() ?: 0.0)
        val durationMinutes = doc.getLong("durationMinutes")?.toInt() ?: 30
        val description = doc.getString("description") ?: ""
        val iconName = doc.getString("iconName") ?: "content_cut"
        val isActive = doc.getBoolean("isActive") ?: true

        return ServiceModel(
            id = id,
            name = name,
            category = category,
            price = price,
            durationMinutes = durationMinutes,
            description = description,
            iconName = iconName,
            isActive = isActive
        )
    }

    private fun docToAppointmentModel(doc: DocumentSnapshot): AppointmentModel? {
        val clientName = doc.getString("clientName") ?: return null
        val id = doc.getLong("id") ?: doc.id.toLongOrNull() ?: 0L
        val clientEmail = doc.getString("clientEmail") ?: ""
        val clientPhone = doc.getString("clientPhone") ?: ""
        val barberName = doc.getString("barberName") ?: "Manuel"
        val serviceId = doc.getLong("serviceId") ?: 1L
        val serviceName = doc.getString("serviceName") ?: "Servicio"
        val servicePrice = doc.getDouble("servicePrice") ?: (doc.getLong("servicePrice")?.toDouble() ?: 0.0)
        val date = doc.getString("date") ?: ""
        val timeSlot = doc.getString("timeSlot") ?: ""
        val status = doc.getString("status") ?: "CONFIRMED"
        val notes = doc.getString("notes") ?: ""
        val createdAt = doc.getLong("createdAt") ?: 0L

        return AppointmentModel(
            id = id,
            clientName = clientName,
            clientEmail = clientEmail,
            clientPhone = clientPhone,
            barberName = barberName,
            serviceId = serviceId,
            serviceName = serviceName,
            servicePrice = servicePrice,
            date = date,
            timeSlot = timeSlot,
            status = status,
            notes = notes,
            createdAt = createdAt
        )
    }

    private fun docToAvailabilityBlockModel(doc: DocumentSnapshot): AvailabilityBlockModel? {
        val date = doc.getString("date") ?: return null
        val id = doc.getLong("id") ?: doc.id.toLongOrNull() ?: 0L
        val blockType = doc.getString("blockType") ?: "TIME_RANGE"
        val startTime = doc.getString("startTime") ?: ""
        val endTime = doc.getString("endTime") ?: ""
        val reason = doc.getString("reason") ?: "Bloqueado"

        return AvailabilityBlockModel(
            id = id,
            blockType = blockType,
            date = date,
            startTime = startTime,
            endTime = endTime,
            reason = reason
        )
    }

    private fun docToClientUserModel(doc: DocumentSnapshot): ClientUserModel? {
        val email = doc.getString("email") ?: doc.getString("mail") ?: doc.id
        val name = doc.getString("name")
            ?: doc.getString("displayName")
            ?: doc.getString("fullName")
            ?: email.substringBefore("@")
        val id = doc.getLong("id") ?: doc.id.toLongOrNull() ?: System.currentTimeMillis()
        val phone = doc.getString("phone") ?: doc.getString("phoneNumber") ?: ""
        val role = "CLIENT" // El rol de administrador solo depende de admins/{uid}
        val preferredBarber = doc.getString("preferredBarber") ?: "Manuel"
        val avatarInitials = doc.getString("avatarInitials") ?: getInitials(name)
        val notes = doc.getString("notes") ?: ""
        val createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis()

        return ClientUserModel(
            id = id,
            name = name,
            email = email,
            phone = phone,
            role = role,
            preferredBarber = preferredBarber,
            avatarInitials = avatarInitials,
            notes = notes,
            createdAt = createdAt
        )
    }

    private fun docToNotificationModel(doc: DocumentSnapshot): NotificationModel? {
        val title = doc.getString("title") ?: return null
        val id = doc.getLong("id") ?: doc.id.toLongOrNull() ?: 0L
        val message = doc.getString("message") ?: ""
        val timestamp = doc.getLong("timestamp") ?: 0L
        val isRead = doc.getBoolean("isRead") ?: false
        val appointmentId = doc.getLong("appointmentId")
        val type = doc.getString("type") ?: "SYSTEM"

        return NotificationModel(
            id = id,
            title = title,
            message = message,
            timestamp = timestamp,
            isRead = isRead,
            appointmentId = appointmentId,
            type = type
        )
    }

    private fun emailToDocId(email: String): String {
        return normalizeEmail(email).replace(".", "_").replace("@", "_at_")
    }

    private fun normalizeEmail(email: String): String = email.trim().lowercase()

    /** Id ordenado por fecha y sin colisiones entre altas del mismo milisegundo. */
    private fun newId(): Long = System.currentTimeMillis() * 1000 + Random.nextLong(1000)

    private fun getInitials(name: String): String {
        val parts = name.trim().split(" ").filter { it.isNotBlank() }
        return when {
            parts.size >= 2 -> "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
            parts.size == 1 && parts[0].isNotEmpty() -> "${parts[0].first().uppercaseChar()}"
            else -> "MF"
        }
    }

    /** Crea el catálogo inicial si no hay servicios. Solo la puede ejecutar un administrador. */
    suspend fun seedDefaultServicesIfEmpty() {
        val servicesSnapshot = servicesCollection.limit(1).get().await()
        if (servicesSnapshot.isEmpty) {
            val defaultServices = listOf(
                ServiceModel(
                    id = 1,
                    name = "Corte Clásico ManFar",
                    category = "Cabello",
                    price = 18.0,
                    durationMinutes = 30,
                    description = "Corte a tijera o máquina tradicional con lavado aromático y peinado final.",
                    iconName = "content_cut",
                    isActive = true
                ),
                ServiceModel(
                    id = 2,
                    name = "Degradado VIP / Skin Fade",
                    category = "Cabello",
                    price = 22.0,
                    durationMinutes = 45,
                    description = "Fade milimétrico rasurado a navaja con sombreado perfecto y fijación premium.",
                    iconName = "content_cut",
                    isActive = true
                ),
                ServiceModel(
                    id = 3,
                    name = "Arreglo de Barba & Perfilado",
                    category = "Barba",
                    price = 14.0,
                    durationMinutes = 25,
                    description = "Recorte con degradado, perfilado a navaja y tratamiento de aceites esenciales.",
                    iconName = "face",
                    isActive = true
                ),
                ServiceModel(
                    id = 4,
                    name = "Combo Total: Corte + Barba + Ritual",
                    category = "Combos",
                    price = 32.0,
                    durationMinutes = 60,
                    description = "La experiencia completa de ManFar: corte estilizado, toalla caliente y barba VIP.",
                    iconName = "star",
                    isActive = true
                ),
                ServiceModel(
                    id = 5,
                    name = "Tratamiento Capilar & Masaje",
                    category = "Cuidado",
                    price = 16.0,
                    durationMinutes = 20,
                    description = "Exfoliación de cuero cabelludo, mascarilla fortalecedora y masaje relajante.",
                    iconName = "spa",
                    isActive = true
                ),
                ServiceModel(
                    id = 6,
                    name = "Diseño de Cejas & Navaja",
                    category = "Detalle",
                    price = 8.0,
                    durationMinutes = 15,
                    description = "Limpieza geométrica y definición de cejas con navaja barbera.",
                    iconName = "remove_red_eye",
                    isActive = true
                )
            )

            for (service in defaultServices) {
                insertService(service)
            }
        }
    }

    companion object {
        const val ADMIN_RECIPIENT = "ADMIN"
        private const val TAG = "BarbershopRepository"
    }
}
