package cl.inacap.invernaderoiot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URL

object VerificadorEsp32Local {

    const val VERSION = "7.33.11"

    data class Identidad(
        val dispositivoId: String,
        val nombre: String,
        val tipo: String,
        val origen: String,
        val version: String,
        val versionProtocolo: Int,
        val activo: Boolean,
        val arduinoReal: Boolean,
        val ip: String,
        val puerto: Int
    )

    data class Resultado(
        val correcto: Boolean,
        val identidad: Identidad? = null,
        val mensaje: String
    )

    suspend fun verificar(
        dispositivo: BuscadorEsp32Local.Dispositivo
    ): Resultado = withContext(Dispatchers.IO) {

        var conexion: HttpURLConnection? = null

        try {

            val ip = dispositivo.ip
            val puerto = dispositivo.puerto

            require(
                ip.matches(
                    Regex("""\d{1,3}(\.\d{1,3}){3}""")
                )
            ) {
                "Direccion IPv4 no valida"
            }

            val direccion = InetAddress.getByName(ip)

            require(direccion.isSiteLocalAddress) {
                "Direccion fuera de la red privada"
            }

            require(puerto in 1..65535) {
                "Puerto no valido"
            }

            val url = URL(
                "http",
                ip,
                puerto,
                "/identidad"
            )

            conexion = url.openConnection(
                Proxy.NO_PROXY
            ) as HttpURLConnection

            conexion.requestMethod = "GET"
            conexion.connectTimeout = 3000
            conexion.readTimeout = 3000
            conexion.instanceFollowRedirects = false
            conexion.useCaches = false

            conexion.setRequestProperty(
                "Accept",
                "application/json"
            )

            require(conexion.responseCode == 200) {
                "Respuesta HTTP no valida"
            }

            require(
                conexion.contentType.orEmpty()
                    .substringBefore(";")
                    .trim()
                    .equals(
                        "application/json",
                        ignoreCase = true
                    )
            ) {
                "Contenido no compatible"
            }

            val datos = conexion.inputStream.use { entrada ->

                val salida = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(1024)

                var total = 0

                while (true) {

                    val cantidad = entrada.read(buffer)

                    if (cantidad == -1) break

                    total += cantidad

                    require(total <= 8192) {
                        "Respuesta demasiado extensa"
                    }

                    salida.write(buffer, 0, cantidad)
                }

                salida.toString("UTF-8")
            }

            val json = JSONObject(datos)

            val identidad = Identidad(
                dispositivoId =
                    json.getString("dispositivoId"),
                nombre =
                    json.getString("nombre"),
                tipo =
                    json.getString("tipo"),
                origen =
                    json.getString("origen"),
                version =
                    json.getString("version"),
                versionProtocolo =
                    json.getInt("versionProtocolo"),
                activo =
                    json.getBoolean("activo"),
                arduinoReal =
                    json.getBoolean("arduinoReal"),
                ip = ip,
                puerto = puerto
            )

            require(
                identidad.dispositivoId.matches(
                    Regex("[A-Za-z0-9_-]{1,100}")
                )
            ) {
                "Identificador no valido"
            }

            require(
                identidad.nombre.isNotBlank() &&
                identidad.nombre.length <= 100
            ) {
                "Nombre no valido"
            }

            require(identidad.tipo == "ESP32") {
                "Dispositivo incompatible"
            }

            require(identidad.versionProtocolo == 1) {
                "Protocolo incompatible"
            }

            require(identidad.activo) {
                "Dispositivo inactivo"
            }

            require(
                identidad.origen == "SIMULADO" &&
                !identidad.arduinoReal
            ) {
                "Esta version admite solo simulacion"
            }

            Resultado(
                correcto = true,
                identidad = identidad,
                mensaje = "ESP32 simulado compatible"
            )

        } catch (error: CancellationException) {

            throw error

        } catch (error: Exception) {

            Resultado(
                correcto = false,
                mensaje = error.message
                    ?: "Error verificando ESP32"
            )

        } finally {

            conexion?.disconnect()
        }
    }
}