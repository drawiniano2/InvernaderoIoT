package cl.inacap.invernaderoiot

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

// =====================================================
// INVERNADERO IoT - VERSION 7.32.69
// ALMACENAMIENTO PERSISTENTE DE AUDITORIA WIFI
// =====================================================

class AlmacenAuditoriaWifi(context: Context) {

    companion object {
        private val bloqueo = Any()
        private const val VERSION_ALMACEN = 1
    }

    private val directorio = File(
        context.applicationContext.noBackupFilesDir,
        "auditoria_wifi"
    )

    sealed class ResultadoOperacion {

        object Correcto : ResultadoOperacion()

        data class Error(
            val mensaje: String
        ) : ResultadoOperacion()
    }

    // V7.32.69 - PERSISTENCIA REFORZADA

    private fun sincronizarDirectorio(carpeta: File) {

        val descriptor = android.system.Os.open(
            carpeta.absolutePath,
            android.system.OsConstants.O_RDONLY,
            0
        )

        try {

            check(
                android.system.OsConstants.S_ISDIR(
                    android.system.Os.fstat(descriptor).st_mode
                )
            )

            android.system.Os.fsync(descriptor)

        } finally {

            android.system.Os.close(descriptor)
        }
    }

    private fun existeRegistro(ruta: File): Boolean {

        return try {

            android.system.Os.lstat(ruta.absolutePath)
            true

        } catch (error: android.system.ErrnoException) {

            if (
                error.errno !=
                    android.system.OsConstants.ENOENT
            ) {
                throw error
            }

            false
        }
    }

    private fun hash(valor: String): String {

        return MessageDigest
            .getInstance("SHA-256")
            .digest(valor.toByteArray(Charsets.UTF_8))
            .joinToString("") {
                "%02x".format(it.toInt() and 0xff)
            }
    }

    private fun serializar(
        registro: RegistroAuditoriaWifi
    ): JSONObject {

        return JSONObject(
            registro.datosAuditoria()
        ).apply {
            put("versionAlmacen", VERSION_ALMACEN)
        }
    }

    private fun coincide(
        archivo: AtomicFile,
        esperado: JSONObject
    ): Boolean {

        val existente = JSONObject(
            archivo.readFully()
                .toString(Charsets.UTF_8)
        )

        if (existente.length() != esperado.length()) {
            return false
        }

        val claves = esperado.keys()

        while (claves.hasNext()) {

            val clave = claves.next()

            if (
                !existente.has(clave) ||
                existente.get(clave) != esperado.get(clave)
            ) {
                // JSON puede representar enteros como Int o Long.
                val actual = existente.opt(clave)
                val requerido = esperado.opt(clave)

                if (
                    actual !is Number ||
                    requerido !is Number ||
                    actual.toString() != requerido.toString()
                ) {
                    return false
                }
            }
        }

        return true
    }

    fun guardar(
        registro: RegistroAuditoriaWifi
    ): ResultadoOperacion = synchronized(bloqueo) {

        if (!registro.esValido()) {

            return@synchronized ResultadoOperacion.Error(
                "Registro de auditoria invalido."
            )
        }

        try {

            val carpetaUsuario = File(
                directorio,
                hash(registro.comando.uid)
            )

            if (
                !carpetaUsuario.isDirectory &&
                !carpetaUsuario.mkdirs()
            ) {

                return@synchronized ResultadoOperacion.Error(
                    "No fue posible crear el directorio."
                )
            }

            val destino = File(
                carpetaUsuario,
                "${registro.clave}.json"
            )

            sincronizarDirectorio(
                directorio.parentFile
                    ?: error("Directorio privado no disponible.")
            )

            sincronizarDirectorio(directorio)
            sincronizarDirectorio(carpetaUsuario)

            for (sufijo in listOf(".bak", ".new")) {

                if (existeRegistro(File(destino.path + sufijo))) {

                    return@synchronized ResultadoOperacion.Error(
                        "Persistencia de auditoria ambigua."
                    )
                }
            }

            val archivo = AtomicFile(destino)

            val esperado = serializar(registro)

            if (existeRegistro(destino)) {

                return@synchronized if (
                    coincide(archivo, esperado)
                ) {

                    ResultadoOperacion.Correcto

                } else {

                    ResultadoOperacion.Error(
                        "Conflicto de evidencia de auditoria."
                    )
                }
            }

            val salida = archivo.startWrite()

            try {

                salida.write(
                    esperado.toString()
                        .toByteArray(Charsets.UTF_8)
                )

                salida.flush()

                salida.fd.sync()

                archivo.finishWrite(salida)

            } catch (error: Exception) {

                archivo.failWrite(salida)

                throw error
            }

            sincronizarDirectorio(carpetaUsuario)

            if (!coincide(archivo, esperado)) {

                return@synchronized ResultadoOperacion.Error(
                    "Escritura de auditoria no verificada."
                )
            }

            ResultadoOperacion.Correcto

        } catch (_: Exception) {

            ResultadoOperacion.Error(
                "Error de almacenamiento de auditoria WiFi."
            )
        }
    }
}