package cl.inacap.invernaderoiot

import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

// =====================================================
// INVERNADERO IoT - VERSION 7.32.32
// ETAPA 05.2.5.7.2 - VERIFICACION DIRECTA EN SERVIDOR
// =====================================================

internal class VerificadorConfirmacionWifi {

    companion object {

        private const val BASE_DATOS =
            "https://invernaderoiot-1f128-default-rtdb.firebaseio.com"

        private const val TIEMPO_CONEXION_MS = 5000

        private const val TIEMPO_LECTURA_MS = 5000

        private const val MAX_BYTES = 8192

        private const val TIEMPO_TOTAL_MS = 10000L

        private val camposComando = setOf(
            "id",
            "dispositivoId",
            "uid",
            "actuador",
            "valor",
            "fecha"
        )

        private val camposConfirmacion = setOf(
            "comandoId",
            "dispositivoId",
            "resultado",
            "fecha"
        )
    }

    sealed interface Resultado {

        data class Verificado(
            val confirmacion: ProtocoloWifiIoT.Confirmacion
        ) : Resultado

        data object SinConfirmacion : Resultado

        data class Incierto(
            val mensaje: String
        ) : Resultado
    }

    private fun enteroEstricto(
        objeto: JSONObject,
        campo: String
    ): Long {

        return when (val valor = objeto.get(campo)) {

            is Int -> valor.toLong()

            is Long -> valor

            else -> throw IllegalArgumentException(
                "Campo numerico invalido."
            )
        }
    }

    private fun textoEstricto(
        objeto: JSONObject,
        campo: String
    ): String {

        return objeto.get(campo) as? String
            ?: throw IllegalArgumentException(
                "Campo textual invalido."
            )
    }

    private fun tiempoRestanteMs(
        limiteMs: Long
    ): Int {

        check(!Thread.currentThread().isInterrupted) {
            "Verificacion interrumpida."
        }

        val restante =
            limiteMs - SystemClock.elapsedRealtime()

        check(restante > 0L) {
            "Presupuesto temporal agotado."
        }

        return restante
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
    }

    private fun consultarRegistro(
        nodo: String,
        comando: ProtocoloWifiIoT.Comando,
        token: String,
        limiteMs: Long
    ): JSONObject? {

        tiempoRestanteMs(limiteMs)

        require(
            nodo == ProtocoloWifiIoT.NODO_COMANDOS ||
                nodo == ProtocoloWifiIoT.NODO_CONFIRMACIONES
        )

        require(comando.esValido())

        require(token.isNotBlank())

        val tokenCodificado =
            URLEncoder.encode(token, "UTF-8")

        val direccion =
            "$BASE_DATOS/${ProtocoloWifiIoT.RAIZ}/" +
                "$nodo/${comando.dispositivoId}/" +
                "${comando.id}.json?auth=$tokenCodificado"

        val conexion =
            URL(direccion).openConnection()
                as HttpsURLConnection

        try {

            conexion.requestMethod = "GET"

            conexion.connectTimeout =
                minOf(
                    TIEMPO_CONEXION_MS,
                    tiempoRestanteMs(limiteMs)
                )

            conexion.readTimeout =
                minOf(
                    TIEMPO_LECTURA_MS,
                    tiempoRestanteMs(limiteMs)
                )

            conexion.useCaches = false

            conexion.instanceFollowRedirects = false

            conexion.setRequestProperty(
                "Cache-Control",
                "no-cache, no-store"
            )

            conexion.setRequestProperty(
                "Accept",
                "application/json"
            )

            if (conexion.responseCode != 200) {

                throw IllegalStateException(
                    "Consulta no autorizada o no disponible."
                )
            }

            tiempoRestanteMs(limiteMs)

            val contenido = conexion.inputStream.use { entrada ->

                val salida = ByteArrayOutputStream()

                val buffer = ByteArray(1024)

                while (true) {

                    tiempoRestanteMs(limiteMs)

                    val cantidad = entrada.read(buffer)

                    tiempoRestanteMs(limiteMs)

                    if (cantidad == -1) {
                        break
                    }

                    if (salida.size() + cantidad > MAX_BYTES) {

                        throw IllegalStateException(
                            "Respuesta demasiado extensa."
                        )
                    }

                    salida.write(
                        buffer,
                        0,
                        cantidad
                    )
                }

                salida.toString("UTF-8").trim()
            }

            tiempoRestanteMs(limiteMs)

            if (contenido == "null") {
                return null
            }

            return JSONObject(contenido)

        } finally {

            conexion.disconnect()
        }
    }

    private fun correspondeComando(
        objeto: JSONObject,
        comando: ProtocoloWifiIoT.Comando
    ): Boolean {

        return objeto.keys().asSequence().toSet() ==
            camposComando &&

            enteroEstricto(objeto, "id") ==
                comando.id &&

            textoEstricto(objeto, "dispositivoId") ==
                comando.dispositivoId &&

            textoEstricto(objeto, "uid") ==
                comando.uid &&

            textoEstricto(objeto, "actuador") ==
                comando.actuador.name &&

            enteroEstricto(objeto, "valor") ==
                comando.valor.toLong() &&

            enteroEstricto(objeto, "fecha") ==
                comando.fecha
    }

    private fun interpretarConfirmacion(
        objeto: JSONObject,
        comando: ProtocoloWifiIoT.Comando
    ): ProtocoloWifiIoT.Confirmacion {

        require(
            objeto.keys().asSequence().toSet() ==
                camposConfirmacion
        )

        val confirmacion =
            ProtocoloWifiIoT.Confirmacion(

                comandoId =
                    enteroEstricto(objeto, "comandoId"),

                dispositivoId =
                    textoEstricto(objeto, "dispositivoId"),

                resultado =
                    ProtocoloWifiIoT.ResultadoComando.valueOf(
                        textoEstricto(objeto, "resultado")
                    ),

                fecha =
                    enteroEstricto(objeto, "fecha")
            )

        require(confirmacion.esValida())

        require(confirmacion.comandoId == comando.id)

        require(
            confirmacion.dispositivoId ==
                comando.dispositivoId
        )

        require(confirmacion.fecha >= comando.fecha)

        return confirmacion
    }

    fun verificar(
        comando: ProtocoloWifiIoT.Comando,
        token: String
    ): Resultado {

        if (Looper.myLooper() == Looper.getMainLooper()) {

            return Resultado.Incierto(
                "Consulta prohibida en el hilo principal."
            )
        }

        if (!comando.esValido() || token.isBlank()) {

            return Resultado.Incierto(
                "Parametros de verificacion invalidos."
            )
        }

        val limiteMs =
            SystemClock.elapsedRealtime() +
                TIEMPO_TOTAL_MS

        return try {

            val registro = consultarRegistro(
                ProtocoloWifiIoT.NODO_COMANDOS,
                comando,
                token,
                limiteMs
            )

            if (registro == null) {

                return Resultado.Incierto(
                    "Comando no encontrado en servidor."
                )
            }

            if (!correspondeComando(registro, comando)) {

                return Resultado.Incierto(
                    "Identidad del comando no coincidente."
                )
            }

            val respuesta = consultarRegistro(
                ProtocoloWifiIoT.NODO_CONFIRMACIONES,
                comando,
                token,
                limiteMs
            )

            if (respuesta == null) {

                return Resultado.SinConfirmacion
            }

            val confirmacion = interpretarConfirmacion(
                respuesta,
                comando
            )

            if (
                confirmacion.resultado ==
                    ProtocoloWifiIoT.ResultadoComando.ERROR
            ) {

                return Resultado.Incierto(
                    "El dispositivo informa ERROR."
                )
            }

            tiempoRestanteMs(limiteMs)

            Resultado.Verificado(confirmacion)

        } catch (_: Exception) {

            Resultado.Incierto(
                "Verificacion directa no completada."
            )
        }
    }
}