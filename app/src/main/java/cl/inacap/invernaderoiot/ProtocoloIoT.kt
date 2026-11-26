package cl.inacap.invernaderoiot

// =====================================================
// INVERNADERO IoT - VERSION 7.25.2
// ETAPA 03.3 - PROTOCOLO DE COMUNICACION
// =====================================================

object ProtocoloIoT {

    const val INTERVALO_SENSOR_MS = 2000L
    const val TIEMPO_RESPUESTA_MS = 5000L
    const val TIEMPO_SIN_DATOS_MS = 10000L

    const val RIEGO_MIN_SEGUNDOS = 1
    const val RIEGO_MAX_SEGUNDOS = 30

    const val MAX_LONGITUD_MENSAJE = 128

    // =================================================
    // ETAPA 03.8.4.2 - ENDURECIMIENTO DEL PROTOCOLO
    // INVERNADERO IoT - VERSION 7.30.5
    // =================================================

    const val ID_COMANDO_MIN = 1L
    const val ID_COMANDO_MAX = 2147483647L

    private val formatoIdComando =
        Regex("[1-9][0-9]{0,9}")

    private fun idComandoValido(id: Long): Boolean {

        return id in ID_COMANDO_MIN..ID_COMANDO_MAX
    }

    private fun interpretarIdComando(
        texto: String
    ): Long? {

        if (!formatoIdComando.matches(texto)) {
            return null
        }

        val id = texto.toLongOrNull()
            ?: return null

        return if (idComandoValido(id)) {
            id
        } else {
            null
        }
    }


    // =================================================
    // MENSAJES RECIBIDOS
    // =================================================

    sealed interface Mensaje {

        data class Sensor(
            val temperatura: Double,
            val humedad: Double
        ) : Mensaje

        data class Ventilador(
            val encendido: Boolean
        ) : Mensaje

        // ETAPA 03.6.6.2.1 - CORRELACION DE RESPUESTAS
        // INVERNADERO IoT - VERSION 7.27.5

        data class ConfirmacionVentilador(
            val id: Long,
            val encendido: Boolean
        ) : Mensaje

        data class Bomba(
            val encendida: Boolean
        ) : Mensaje

        // ETAPA 03.7.2 - PROTOCOLO DE RIEGO
        // INVERNADERO IoT - VERSION 7.29.1

        data class ConfirmacionBomba(
            val id: Long,
            val encendida: Boolean
        ) : Mensaje

        data class TiempoRiego(
            val segundosRestantes: Int
        ) : Mensaje

        data class Confirmacion(
            val id: Long
        ) : Mensaje

        data class Error(
            val codigo: String
        ) : Mensaje

        data object Pong : Mensaje
    }

    // =================================================
    // COMANDOS ENVIADOS
    // =================================================

    fun ventilador(
        id: Long,
        encender: Boolean
    ): String {

        require(idComandoValido(id)) {
            "Identificador de comando fuera de rango."
        }

        val estado = if (encender) 1 else 0

        return "CMD;$id;FAN;$estado\n"
    }

    fun activarRiego(
        id: Long,
        segundos: Int
    ): String {

        require(idComandoValido(id)) {
            "Identificador de comando fuera de rango."
        }

        require(
            segundos in
                RIEGO_MIN_SEGUNDOS..RIEGO_MAX_SEGUNDOS
        ) {
            "Duracion de riego fuera de rango."
        }

        return "CMD;$id;PUMP;$segundos\n"
    }

    fun detenerRiego(id: Long): String {

        require(idComandoValido(id)) {
            "Identificador de comando fuera de rango."
        }

        return "CMD;$id;PUMP;0\n"
    }

    fun solicitarEstado(): String {
        return "STATUS\n"
    }

    fun ping(): String {
        return "PING\n"
    }

    // =================================================
    // INTERPRETACION DE MENSAJES
    // =================================================

    fun interpretar(linea: String): Mensaje? {

        val texto = linea.removeSuffix("\r")

        if (texto.any { it !in ' '..'~' }) {
            return null
        }

        if (texto != texto.trim()) {
            return null
        }

        if (
            texto.isEmpty() ||
            texto.length > MAX_LONGITUD_MENSAJE
        ) {
            return null
        }

        val partes = texto.split(";")

        return when (partes.firstOrNull()) {

            "SENSOR" -> {

                if (partes.size != 3) {
                    return null
                }

                val temperatura =
                    partes[1].toDoubleOrNull()
                        ?: return null

                val humedad =
                    partes[2].toDoubleOrNull()
                        ?: return null

                if (
                    !temperatura.isFinite() ||
                    !humedad.isFinite() ||
                    temperatura !in 0.0..50.0 ||
                    humedad !in 0.0..100.0
                ) {
                    return null
                }

                Mensaje.Sensor(
                    temperatura,
                    humedad
                )
            }

            "FAN" -> {

                if (partes.size != 2) {
                    return null
                }

                when (partes[1]) {

                    "1" -> Mensaje.Ventilador(true)

                    "0" -> Mensaje.Ventilador(false)

                    else -> null
                }
            }

            "FAN_ACK" -> {

                if (partes.size != 3) {
                    return null
                }

                val id =
                    interpretarIdComando(partes[1])
                        ?: return null

                val encendido =
                    when (partes[2]) {

                        "1" -> true

                        "0" -> false

                        else -> return null
                    }

                Mensaje.ConfirmacionVentilador(
                    id = id,
                    encendido = encendido
                )
            }

            "PUMP" -> {

                if (partes.size != 2) {
                    return null
                }

                when (partes[1]) {

                    "1" -> Mensaje.Bomba(true)

                    "0" -> Mensaje.Bomba(false)

                    else -> null
                }
            }

            "PUMP_ACK" -> {

                if (partes.size != 3) {
                    return null
                }

                val id =
                    interpretarIdComando(partes[1])
                        ?: return null

                val encendida =
                    when (partes[2]) {

                        "1" -> true

                        "0" -> false

                        else -> return null
                    }

                Mensaje.ConfirmacionBomba(
                    id = id,
                    encendida = encendida
                )
            }

            "PUMP_TIME" -> {

                if (partes.size != 2) {
                    return null
                }

                val segundos =
                    partes[1].toIntOrNull()
                        ?: return null

                if (
                    segundos !in
                        0..RIEGO_MAX_SEGUNDOS
                ) {
                    return null
                }

                Mensaje.TiempoRiego(
                    segundosRestantes = segundos
                )
            }

            "ACK" -> {

                if (partes.size != 2) {
                    return null
                }

                val id =
                    interpretarIdComando(partes[1])
                        ?: return null

                Mensaje.Confirmacion(id)
            }

            "ERROR" -> {

                if (partes.size != 2) {
                    return null
                }

                val codigo = partes[1]

                if (
                    !codigo.matches(
                        Regex("[A-Z0-9_]{1,32}")
                    )
                ) {
                    return null
                }

                Mensaje.Error(codigo)
            }

            "PONG" -> {

                if (partes.size == 1) {
                    Mensaje.Pong
                } else {
                    null
                }
            }

            else -> null
        }
    }

    // =================================================
    // RECONSTRUCCION DE MENSAJES BLUETOOTH
    // =================================================

    class Receptor {

        private val buffer = StringBuilder()

        private var descartando = false

        private var retornoCarroPendiente = false

        fun procesar(
            datos: ByteArray
        ): List<Mensaje> {

            val mensajes =
                mutableListOf<Mensaje>()

            for (dato in datos) {

                val caracter =
                    (dato.toInt() and 0xFF).toChar()

                when {

                    caracter == '\n' -> {

                        if (!descartando) {

                            interpretar(
                                buffer.toString()
                            )?.let {
                                mensajes.add(it)
                            }
                        }

                        buffer.clear()
                        descartando = false
                        retornoCarroPendiente = false
                    }

                    descartando -> {
                        // Esperar el siguiente salto de linea.
                    }

                    retornoCarroPendiente -> {

                        buffer.clear()
                        descartando = true
                        retornoCarroPendiente = false
                    }

                    caracter == '\r' -> {

                        retornoCarroPendiente = true
                    }

                    caracter !in ' '..'~' -> {

                        buffer.clear()
                        descartando = true
                    }

                    buffer.length >=
                        MAX_LONGITUD_MENSAJE -> {

                        buffer.clear()
                        descartando = true
                    }

                    else -> {
                        buffer.append(caracter)
                    }
                }
            }

            return mensajes
        }

        fun reiniciar() {

            buffer.clear()
            descartando = false
            retornoCarroPendiente = false
        }
    }
}