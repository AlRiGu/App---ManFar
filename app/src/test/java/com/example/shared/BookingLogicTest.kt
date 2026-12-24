package com.example.shared

import com.example.shared.logic.BarbershopCoreLogic
import com.example.shared.model.AvailabilityBlockModel
import com.example.shared.util.generateBookingDays
import com.example.shared.util.isValidIsoDate
import com.example.shared.util.normalizeTime
import com.example.shared.util.plusDaysIso
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookingLogicTest {
    private val date = "2026-12-24"

    private fun available(
        duration: Int = 30,
        occupied: Set<String> = emptySet(),
        blocks: List<AvailabilityBlockModel> = emptyList(),
        now: String = "2026-12-23T10:00"
    ) = BarbershopCoreLogic.computeAvailableTimeSlots(date, occupied, blocks, duration, now)
        .filter { it.isAvailable }.map { it.time }

    private fun block(start: String, end: String) =
        AvailabilityBlockModel(date = date, startTime = start, endTime = end)

    @Test
    fun `un servicio largo ocupa todos los huecos que cubre`() {
        assertEquals(listOf("10:30", "11:15"), BarbershopCoreLogic.slotsCoveredBy("10:30", 60))
        assertEquals(listOf("10:30"), BarbershopCoreLogic.slotsCoveredBy("10:30", 45))
        assertEquals(listOf("13:30"), BarbershopCoreLogic.slotsCoveredBy("13:30", 60))
    }

    @Test
    fun `una cita fuera de la rejilla ocupa los huecos con los que se solapa`() {
        assertEquals(listOf("10:30", "11:15"), BarbershopCoreLogic.slotsCoveredBy("11:00", 30))
    }

    @Test
    fun `no se ofrece un hueco donde el servicio no cabe`() {
        val occupied = setOf("11:15")
        assertTrue("10:30" in available(duration = 45, occupied = occupied))
        assertFalse("10:30" in available(duration = 60, occupied = occupied))
        assertFalse("11:15" in available(duration = 30, occupied = occupied))
    }

    @Test
    fun `la hora de fin de un bloqueo queda libre`() {
        val free = available(blocks = listOf(block("14:00", "15:00")))
        assertTrue("15:00" in free)
        assertTrue("13:30" in free)
    }

    @Test
    fun `un bloqueo afecta a los servicios que terminarian dentro`() {
        assertFalse("13:30" in available(duration = 45, blocks = listOf(block("14:00", "15:00"))))
    }

    @Test
    fun `un bloqueo antiguo sin cero inicial tambien bloquea`() {
        val free = available(blocks = listOf(block("9:00", "11:00")))
        assertEquals("11:15", free.first())
    }

    @Test
    fun `un dia completo bloqueado no tiene huecos`() {
        val fullDay = AvailabilityBlockModel(date = date, blockType = "FULL_DAY", reason = "Festivo")
        assertTrue(available(blocks = listOf(fullDay)).isEmpty())
    }

    @Test
    fun `no se ofrecen horas pasadas`() {
        assertEquals("12:00", available(now = "${date}T11:20").first())
        assertTrue(available(now = "2026-12-25T00:00").isEmpty())
    }

    @Test
    fun `los dias cruzan meses y anos`() {
        assertEquals("2027-01-01", plusDaysIso("2026-12-31", 1))
        assertEquals("2028-02-29", plusDaysIso("2028-03-01", -1))
        val days = generateBookingDays("2026-12-24")
        assertEquals(14, days.size)
        assertEquals("Jue 24 Dic", days.first().fullLabel)
        assertEquals("2027-01-06", days.last().isoDate)
    }

    @Test
    fun `valida fechas y horas`() {
        assertTrue(isValidIsoDate("2028-02-29"))
        assertFalse(isValidIsoDate("2026-02-29"))
        assertFalse(isValidIsoDate("24-12-2026"))
        assertEquals("09:00", normalizeTime("9:00"))
        assertNull(normalizeTime("24:00"))
        assertNull(normalizeTime("nueve"))
    }

    @Test
    fun `el cliente no ve el motivo de un bloqueo`() {
        val slots = BarbershopCoreLogic.computeAvailableTimeSlots(
            selectedDate = "2030-01-10",
            occupiedSlots = emptySet(),
            blocks = listOf(
                AvailabilityBlockModel(date = "2030-01-10", blockType = "FULL_DAY", reason = "Médico")
            ),
            durationMinutes = 30,
            nowIso = "2030-01-01T09:00"
        )

        assertTrue(slots.isNotEmpty())
        assertTrue(slots.all { !it.isAvailable && it.unavailableReason == "Bloqueado" })
    }
}
