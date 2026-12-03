package cl.inacap.invernaderoiot

import android.content.Context

// U3.02.7.5.5.7 - PERSISTENCIA DEL ENLACE ESP32

class AlmacenEnlaceEsp32(context: Context) {

    private val preferencias =
        context.applicationContext.getSharedPreferences(
            "enlace_esp32",
            Context.MODE_PRIVATE
        )

    private fun clave(uid: String): String {
        return "esp32_$uid"
    }

    fun configurado(uid: String): Boolean {
        return uid.isNotBlank() &&
            preferencias.contains(clave(uid))
    }

    fun obtener(uid: String): String? {

        if (uid.isBlank()) return null

        val dispositivoId =
            preferencias.getString(clave(uid), null)
                ?: return null

        return dispositivoId.takeIf {
            ProtocoloWifiIoT.identificadorValido(it)
        }
    }

    fun guardar(
        uid: String,
        dispositivoId: String
    ): Boolean {

        if (
            uid.isBlank() ||
            !ProtocoloWifiIoT.identificadorValido(dispositivoId)
        ) {
            return false
        }

        return preferencias.edit()
            .putString(clave(uid), dispositivoId)
            .commit()
    }

    fun eliminar(uid: String): Boolean {

        if (uid.isBlank()) return false

        // Desenlace explicito y persistente.
        return preferencias.edit()
            .putString(clave(uid), "")
            .commit()
    }
}