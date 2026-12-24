package com.example.shared.logic

import com.example.shared.model.AppointmentModel
import com.example.shared.model.AvailabilityBlockModel
import com.example.shared.model.BusinessKpis
import com.example.shared.model.ClientUserModel
import com.example.shared.model.ServiceModel
import com.example.shared.model.ServiceRevenueShare
import com.example.shared.model.TimeSlotItem
import com.example.shared.util.parseTimeToMinutes

object BarbershopCoreLogic {

    const val SLOT_LENGTH_MINUTES = 45

    val STANDARD_TIME_SLOTS = listOf(
        "09:00", "09:45", "10:30", "11:15", "12:00",
        "12:45", "13:30", "15:00", "15:45", "16:30",
        "17:15", "18:00", "18:45", "19:30"
    )

    fun calculateBusinessKpis(
        appointments: List<AppointmentModel>,
        clients: List<ClientUserModel>,
        todayDateStr: String
    ): BusinessKpis {
        val completed = appointments.filter { it.status == "COMPLETED" }
        val confirmedFuture = appointments.filter { it.status == "CONFIRMED" }
        val totalRevenue = completed.sumOf { it.servicePrice }
        val completedCount = completed.size
        val avgTicket = if (completedCount > 0) totalRevenue / completedCount else 0.0
        val todayCount = appointments.count { it.date == todayDateStr && it.status != "CANCELLED" }
        val projectedRevenue = confirmedFuture.sumOf { it.servicePrice }

        return BusinessKpis(
            totalRevenue = totalRevenue,
            completedAppointmentsCount = completedCount,
            averageTicket = avgTicket,
            totalClientsCount = maxOf(clients.size, 4),
            todayAppointmentsCount = todayCount,
            projectedRevenue = projectedRevenue
        )
    }

    /**
     * Huecos de la agenda que ocupa un servicio de [durationMinutes] que empieza a las [startTime].
     * Un servicio de 60 min a las 10:30 ocupa 10:30 y 11:15.
     */
    fun slotsCoveredBy(
        startTime: String,
        durationMinutes: Int,
        baseSlots: List<String> = STANDARD_TIME_SLOTS
    ): List<String> {
        val start = parseTimeToMinutes(startTime) ?: return emptyList()
        val end = start + maxOf(durationMinutes, 1)
        return baseSlots.filter { slot ->
            val slotStart = parseTimeToMinutes(slot) ?: return@filter false
            slotStart < end && slotStart + SLOT_LENGTH_MINUTES > start
        }
    }

    /** Bloqueo que se solapa con el servicio, o null. La hora de fin del bloqueo queda libre. */
    fun findOverlappingBlock(
        startTime: String,
        durationMinutes: Int,
        dayBlocks: List<AvailabilityBlockModel>
    ): AvailabilityBlockModel? {
        dayBlocks.firstOrNull { it.blockType == "FULL_DAY" }?.let { return it }
        val start = parseTimeToMinutes(startTime) ?: return null
        val end = start + maxOf(durationMinutes, 1)
        return dayBlocks.firstOrNull { block ->
            val blockStart = parseTimeToMinutes(block.startTime)
            val blockEnd = parseTimeToMinutes(block.endTime)
            blockStart != null && blockEnd != null && start < blockEnd && end > blockStart
        }
    }

    /**
     * @param occupiedSlots horas ya reservadas en [selectedDate]
     * @param durationMinutes duración del servicio que se quiere reservar
     * @param nowIso fecha y hora local actual (yyyy-MM-ddTHH:mm)
     */
    fun computeAvailableTimeSlots(
        selectedDate: String,
        occupiedSlots: Set<String>,
        blocks: List<AvailabilityBlockModel>,
        durationMinutes: Int,
        nowIso: String,
        baseSlots: List<String> = STANDARD_TIME_SLOTS
    ): List<TimeSlotItem> {
        val dayBlocks = blocks.filter { it.date == selectedDate }

        return baseSlots.map { time ->
            val block = findOverlappingBlock(time, durationMinutes, dayBlocks)
            val reason = when {
                "${selectedDate}T$time" <= nowIso -> "Pasado"
                time in occupiedSlots -> "Ocupado"
                // El motivo puede ser personal: solo se muestra al administrador
                block != null -> "Bloqueado"
                slotsCoveredBy(time, durationMinutes, baseSlots).any { it in occupiedSlots } -> "No cabe"
                else -> null
            }
            TimeSlotItem(time = time, isAvailable = reason == null, unavailableReason = reason ?: "")
        }
    }

    fun computeRevenueShare(
        appointments: List<AppointmentModel>,
        services: List<ServiceModel>
    ): List<ServiceRevenueShare> {
        val validAppointments = appointments.filter { it.status == "COMPLETED" || it.status == "CONFIRMED" }
        val totalRevenue = validAppointments.sumOf { it.servicePrice }
        val colorHexList = listOf(
            0xFFF59E0BL,
            0xFFD4AF37L,
            0xFF3B82F6L,
            0xFF10B981L,
            0xFFA855F7L,
            0xFFEC4899L
        )

        val grouped = validAppointments.groupBy { it.serviceName }
        var colorIdx = 0

        return grouped.map { (serviceName, appts) ->
            val rev = appts.sumOf { it.servicePrice }
            val pct = if (totalRevenue > 0) ((rev / totalRevenue) * 100).toFloat() else 0f
            val cat = services.find { it.name == serviceName }?.category ?: "Servicio"
            val colorHex = colorHexList[colorIdx % colorHexList.size]
            colorIdx++
            ServiceRevenueShare(
                serviceName = serviceName,
                category = cat,
                revenue = rev,
                percentage = pct,
                bookingsCount = appts.size,
                colorHex = colorHex
            )
        }.sortedByDescending { it.revenue }
    }
}
