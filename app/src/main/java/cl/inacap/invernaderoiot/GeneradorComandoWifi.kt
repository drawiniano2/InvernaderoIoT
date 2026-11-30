package cl.inacap.invernaderoiot

import java.security.SecureRandom

// =====================================================
// INVERNADERO IoT - VERSION 7.32.31
// ETAPA 05.2.5.7.4.2 - IDENTIDAD DE COMANDOS WIFI
// =====================================================

internal object GeneradorComandoWifi {

    private val aleatorio = SecureRandom()

    private val bloqueo = Any()

    private var ultimoIdentificador: Long? = null

    private fun generarIdentificador(): Long {

        return synchronized(bloqueo) {

            val minimo =
                ProtocoloIoT.ID_COMANDO_MIN

            val maximo =
                ProtocoloIoT.ID_COMANDO_MAX

            val amplitud =
                maximo - minimo + 1L

            require(
                amplitud in 2L..Int.MAX_VALUE.toLong()
            )

            var candidato: Long

            do {

                candidato =
                    aleatorio.nextInt(
                        amplitud.toInt()
                    ).toLong() + minimo

            } while (
                candidato == ultimoIdentificador
            )

            ultimoIdentificador = candidato

            candidato
        }
    }

    fun crear(
        dispositivoId: String,
        uid: String,
        actuador: ProtocoloWifiIoT.Actuador,
        valor: Int,
        ahoraServidorMs: Long
    ): ProtocoloWifiIoT.Comando {

        require(
            ProtocoloWifiIoT.identificadorValido(
                dispositivoId
            )
        ) {
            "Identificador de dispositivo invalido."
        }

        require(uid.isNotBlank()) {
            "Usuario no identificado."
        }

        require(ahoraServidorMs > 0L) {
            "Fecha del servidor invalida."
        }

        val valorValido = when (actuador) {

            ProtocoloWifiIoT.Actuador.FAN ->
                valor in 0..1

            ProtocoloWifiIoT.Actuador.PUMP ->
                valor in
                    0..ProtocoloIoT.RIEGO_MAX_SEGUNDOS
        }

        require(valorValido) {
            "Valor del actuador invalido."
        }

        val comando = ProtocoloWifiIoT.Comando(

            id = generarIdentificador(),

            dispositivoId = dispositivoId,

            uid = uid,

            actuador = actuador,

            valor = valor,

            fecha = ahoraServidorMs
        )

        check(comando.esValido()) {
            "Comando WiFi invalido."
        }

        return comando
    }
}