package cl.inacap.invernaderoiot

// =====================================================
// INVERNADERO IoT - VERSION 7.32.67
// ETAPA 05.2.2 - CONTRATO DE DATOS WIFI
// =====================================================

object ProtocoloWifiIoT {

    const val RAIZ = "iot_wifi"

    const val NODO_DISPOSITIVOS = "dispositivos"
    const val NODO_ESTADO = "estado"
    const val NODO_TELEMETRIA = "telemetria"
    const val NODO_COMANDOS = "comandos"
    const val NODO_CONFIRMACIONES = "confirmaciones"

    const val VERSION_PROTOCOLO = 1

    const val INTERVALO_TELEMETRIA_MS = 2000L
    const val TIEMPO_SIN_COMUNICACION_MS = 10000L
    const val VIGENCIA_COMANDO_MS = 5000L

    enum class Actuador {
        FAN,
        PUMP
    }

    enum class ResultadoComando {
        EJECUTADO,
        RECHAZADO,
        EXPIRADO,
        ERROR
    }

    data class Telemetria(
        val dispositivoId: String,
        val temperatura: Double,
        val humedad: Double,
        val ventilador: Boolean,
        val bomba: Boolean,
        val segundosRiego: Int,
        val fecha: Long
    ) {

        fun esValida(): Boolean {

            return identificadorValido(dispositivoId) &&
                temperatura.isFinite() &&
                humedad.isFinite() &&
                temperatura in 0.0..50.0 &&
                humedad in 0.0..100.0 &&
                segundosRiego in
                    0..ProtocoloIoT.RIEGO_MAX_SEGUNDOS &&
                (bomba == (segundosRiego > 0)) &&
                fecha > 0L
        }
    }

    data class Comando(
        val id: Long,
        val dispositivoId: String,
        val uid: String,
        val actuador: Actuador,
        val valor: Int,
        val fecha: Long
    ) {

        fun esValido(): Boolean {

            if (
                id !in ProtocoloIoT.ID_COMANDO_MIN..
                    ProtocoloIoT.ID_COMANDO_MAX ||
                !identificadorValido(dispositivoId) ||
                uid.isBlank() ||
                fecha <= 0L
            ) {
                return false
            }

            return when (actuador) {

                Actuador.FAN ->
                    valor in 0..1

                Actuador.PUMP ->
                    valor == 0 ||
                        valor in
                            ProtocoloIoT.RIEGO_MIN_SEGUNDOS..
                                ProtocoloIoT.RIEGO_MAX_SEGUNDOS
            }
        }

        fun vigente(ahoraServidorMs: Long): Boolean {

            return esValido() &&
                ahoraServidorMs >= fecha &&
                ahoraServidorMs - fecha <
                    VIGENCIA_COMANDO_MS
        }
    }

    data class Confirmacion(
        val comandoId: Long,
        val dispositivoId: String,
        val resultado: ResultadoComando,
        val fecha: Long
    ) {

        fun esValida(): Boolean {

            return comandoId in
                ProtocoloIoT.ID_COMANDO_MIN..
                    ProtocoloIoT.ID_COMANDO_MAX &&
                identificadorValido(dispositivoId) &&
                fecha > 0L
        }
    }

    fun identificadorValido(
        identificador: String
    ): Boolean {

        return identificador.matches(
            Regex("[A-Za-z0-9_-]{1,64}")
        )
    }
}