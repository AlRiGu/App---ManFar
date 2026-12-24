package com.example.shared.firebase

import com.example.shared.auth.AuthAccount
import com.example.shared.auth.AuthFailure
import com.example.shared.auth.AuthGateway
import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.FirebaseNetworkException
import dev.gitlive.firebase.FirebaseTooManyRequestsException
import dev.gitlive.firebase.auth.FirebaseAuth
import dev.gitlive.firebase.auth.FirebaseAuthEmailException
import dev.gitlive.firebase.auth.FirebaseAuthUserCollisionException
import dev.gitlive.firebase.auth.FirebaseAuthWeakPasswordException
import dev.gitlive.firebase.auth.FirebaseUser
import dev.gitlive.firebase.auth.auth
import kotlinx.coroutines.CancellationException

class FirebaseAuthGateway(private val auth: FirebaseAuth = Firebase.auth) : AuthGateway {

    override val currentAccount: AuthAccount?
        get() = auth.currentUser?.toAccount()

    override suspend fun signIn(email: String, password: String): AuthAccount =
        translatingErrors("No se pudo entrar. Revisa el correo y la contraseña.") {
            auth.signInWithEmailAndPassword(email.trim(), password).user!!.toAccount()
        }

    override suspend fun signUp(name: String, email: String, password: String): AuthAccount =
        translatingErrors("No se pudo crear la cuenta. Inténtalo de nuevo.") {
            val user = auth.createUserWithEmailAndPassword(email.trim(), password).user!!
            val displayName = name.trim()
            if (displayName.isNotEmpty()) {
                try {
                    user.updateProfile(displayName = displayName)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // La cuenta ya existe: el nombre se guarda igualmente en el perfil
                    println("ManFar: no se pudo guardar el nombre: $e")
                }
            }
            user.toAccount().copy(displayName = displayName.ifEmpty { null })
        }

    override suspend fun signOut() = auth.signOut()

    private fun FirebaseUser.toAccount() = AuthAccount(uid, email, displayName, phoneNumber)

    private suspend fun <T> translatingErrors(defaultMessage: String, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        println("ManFar: error de acceso: $e")
        throw AuthFailure(
            when (e) {
                is FirebaseNetworkException -> "Sin conexión. Comprueba tu red e inténtalo de nuevo."
                is FirebaseTooManyRequestsException -> "Demasiados intentos. Espera unos minutos."
                is FirebaseAuthEmailException -> "El correo no es válido."
                is FirebaseAuthUserCollisionException -> "Ya existe una cuenta con ese correo."
                is FirebaseAuthWeakPasswordException -> "La contraseña es demasiado débil."
                else -> defaultMessage
            },
            e
        )
    }
}
