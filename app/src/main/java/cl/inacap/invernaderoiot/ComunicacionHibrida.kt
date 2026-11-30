package cl.inacap.invernaderoiot

// =====================================================
// INVERNADERO IoT - VERSION 7.32.70
// SELECCION HIBRIDA SEGURA
// =====================================================

object ComunicacionHibrida {

    enum class Modo {
        AUTOMATICO,
        BLUETOOTH,
        WIFI
    }

    enum class Canal {
        NINGUNO,
        BLUETOOTH,
        WIFI
    }

    enum class EstadoConexion {
        NO_DISPONIBLE,
        DESCONECTADO,
        CONECTANDO,
        CONECTADO,
        SIN_COMUNICACION,
        ERROR
    }

    data class EstadoCanal(
        val estado: EstadoConexion =
            EstadoConexion.DESCONECTADO,
        val ultimaComunicacionMs: Long? = null
    ) {

        fun comunicacionVigente(
            ahoraMs: Long
        ): Boolean {

            val ultima = ultimaComunicacionMs
                ?: return false

            return estado == EstadoConexion.CONECTADO &&
                ultima >= 0L &&
                ahoraMs >= ultima &&
                ahoraMs - ultima <
                    ProtocoloIoT.TIEMPO_SIN_DATOS_MS
        }
    }

    data class Estado(
        val modo: Modo = Modo.AUTOMATICO,
        val bluetooth: EstadoCanal = EstadoCanal(),
        val wifi: EstadoCanal = EstadoCanal(),
        val sesionActiva: Boolean = false,
        val rol: String = "",
        val comandoPendiente: Boolean = false,
        val resultadoIncierto: Boolean = false,
        val bluetoothControlDisponible: Boolean = false,
        val wifiControlDisponible: Boolean = false
    )

    fun seleccionarCanal(
        estado: Estado,
        ahoraMs: Long
    ): Canal {

        if (!estado.sesionActiva) {
            return Canal.NINGUNO
        }

        val bluetoothVigente =
            estado.bluetooth.comunicacionVigente(ahoraMs)

        val wifiVigente =
            estado.wifi.comunicacionVigente(ahoraMs)

        return when (estado.modo) {

            Modo.AUTOMATICO -> when {
                wifiVigente -> Canal.WIFI
                bluetoothVigente -> Canal.BLUETOOTH
                else -> Canal.NINGUNO
            }

            Modo.BLUETOOTH -> {
                if (bluetoothVigente) {
                    Canal.BLUETOOTH
                } else {
                    Canal.NINGUNO
                }
            }

            Modo.WIFI -> {
                if (wifiVigente) {
                    Canal.WIFI
                } else {
                    Canal.NINGUNO
                }
            }
        }
    }

    // V7.32.70 - SELECCION INDEPENDIENTE DE CONTROL

    fun canalParaNuevoComando(
        estado: Estado,
        ahoraMs: Long
    ): Canal {

        if (!estado.sesionActiva) {
            return Canal.NINGUNO
        }

        if (
            estado.rol != "administrador" &&
            estado.rol != "operador"
        ) {
            return Canal.NINGUNO
        }

        if (
            estado.comandoPendiente ||
            estado.resultadoIncierto
        ) {
            return Canal.NINGUNO
        }

        val bluetoothDisponible =
            estado.bluetoothControlDisponible &&
                estado.bluetooth.comunicacionVigente(
                    ahoraMs
                )

        val wifiDisponible =
            estado.wifiControlDisponible &&
                estado.wifi.comunicacionVigente(
                    ahoraMs
                )

        return when (estado.modo) {

            Modo.AUTOMATICO -> when {

                wifiDisponible -> Canal.WIFI

                bluetoothDisponible -> Canal.BLUETOOTH

                else -> Canal.NINGUNO
            }

            Modo.BLUETOOTH -> {

                if (bluetoothDisponible) {
                    Canal.BLUETOOTH
                } else {
                    Canal.NINGUNO
                }
            }

            Modo.WIFI -> {

                if (wifiDisponible) {
                    Canal.WIFI
                } else {
                    Canal.NINGUNO
                }
            }
        }
    }
}