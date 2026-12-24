package com.example.shared.repository

import com.example.shared.model.ClientUserModel

/** Destinatario de los avisos del negocio. */
const val ADMIN_RECIPIENT = "ADMIN"

/** Repositorio con lo necesario para abrir la sesión de una cuenta. */
interface ISessionRepository : IBarbershopRepository {
    /** El rol depende únicamente de que exista admins/{uid}. */
    suspend fun isAdmin(uid: String): Boolean

    /** Perfil guardado, o null si no existe. Lanza una excepción si no se ha podido leer. */
    suspend fun findClient(email: String): ClientUserModel?
}
