package cl.inacap.invernaderoiot

// =====================================================
// INVERNADERO IoT - VERSION 7.32.69
// MODELO DE AUDITORIA WIFI
// =====================================================

data class RegistroAuditoriaWifi(

    val comando: ProtocoloWifiIoT.Comando,

    val confirmacion: ProtocoloWifiIoT.Confirmacion

) {

    val canal: String
        get() = "WIFI"

    val clave: String
        get() = "${comando.dispositivoId}_${comando.id}"

    fun esValido(): Boolean {

        return comando.esValido() &&
            confirmacion.esValida() &&
            confirmacion.comandoId == comando.id &&
            confirmacion.dispositivoId ==
                comando.dispositivoId &&
            confirmacion.fecha >= comando.fecha
    }

    fun resultadoDefinitivo(): Boolean {

        if (!esValido()) {
            return false
        }

        return when (confirmacion.resultado) {

            ProtocoloWifiIoT.ResultadoComando.EJECUTADO,
            ProtocoloWifiIoT.ResultadoComando.RECHAZADO,
            ProtocoloWifiIoT.ResultadoComando.EXPIRADO ->
                true

            ProtocoloWifiIoT.ResultadoComando.ERROR ->
                false
        }
    }

    fun datosAuditoria(): Map<String, Any> {

        require(esValido()) {
            "Registro de auditoria WiFi invalido."
        }

        return mapOf(
            "comandoId" to comando.id,
            "dispositivoId" to comando.dispositivoId,
            "uid" to comando.uid,
            "canal" to canal,
            "actuador" to comando.actuador.name,
            "valor" to comando.valor,
            "fechaComando" to comando.fecha,
            "fechaConfirmacion" to confirmacion.fecha,
            "resultado" to confirmacion.resultado.name,
            "resultadoDefinitivo" to resultadoDefinitivo()
        )
    }
}