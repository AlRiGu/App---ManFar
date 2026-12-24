package com.example.shared.auth

/** Cuenta autenticada por el proveedor de acceso. */
data class AuthAccount(
    val uid: String,
    val email: String?,
    val displayName: String?,
    val phone: String?
)

/** Error de acceso con un mensaje listo para mostrar al usuario. */
class AuthFailure(message: String, cause: Throwable? = null) : Exception(message, cause)

interface AuthGateway {
    /** Cuenta con sesión abierta; se conserva entre arranques. */
    val currentAccount: AuthAccount?

    /** Lanza [AuthFailure] si las credenciales no son válidas. */
    suspend fun signIn(email: String, password: String): AuthAccount

    /** Lanza [AuthFailure] si no se puede crear la cuenta. */
    suspend fun signUp(name: String, email: String, password: String): AuthAccount

    suspend fun signOut()
}
