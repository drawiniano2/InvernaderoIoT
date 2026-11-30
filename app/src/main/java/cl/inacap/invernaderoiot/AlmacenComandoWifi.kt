package cl.inacap.invernaderoiot

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import android.system.Os
import android.system.ErrnoException
import android.system.OsConstants
import java.io.ByteArrayOutputStream

// =====================================================
// INVERNADERO IoT - VERSION 7.32.38
// ETAPA 05.2.5.8.6.3 - COMPATIBILIDAD ANDROID
// =====================================================

class AlmacenComandoWifi(context: Context) {

    companion object {

        private const val VERSION_ALMACEN = 2

        private const val VERSION_ALMACEN_ANTERIOR = 1

        private const val NOMBRE_ARCHIVO =
            "comando_wifi_pendiente.json"

        private const val TAMANO_MAXIMO_BYTES = 8192

        private val bloqueo = Any()

        private val camposVersionAnterior = setOf(
            "version",
            "id",
            "dispositivoId",
            "uid",
            "actuador",
            "valor",
            "fecha"
        )

        private val camposEsperados =
            camposVersionAnterior + "fase"
    }

    private val archivoBase = File(
        context.applicationContext.noBackupFilesDir,
        NOMBRE_ARCHIVO
    )

    private val archivo = AtomicFile(archivoBase)

    enum class FasePublicacion {

        GUARDADO,
        PUBLICACION_INICIADA,
        PUBLICADO,
        INCIERTO
    }

    sealed interface ResultadoLectura {

        data object Vacio : ResultadoLectura

        data class Pendiente(
            val comando: ProtocoloWifiIoT.Comando,
            val fase: FasePublicacion =
                FasePublicacion.INCIERTO
        ) : ResultadoLectura

        data class Error(
            val mensaje: String
        ) : ResultadoLectura
    }

    sealed interface ResultadoOperacion {

        data object Correcto : ResultadoOperacion

        data class Error(
            val mensaje: String
        ) : ResultadoOperacion
    }

    private fun serializar(
        comando: ProtocoloWifiIoT.Comando,
        fase: FasePublicacion
    ): JSONObject {

        return JSONObject().apply {

            put("version", VERSION_ALMACEN)
            put("id", comando.id)
            put("dispositivoId", comando.dispositivoId)
            put("uid", comando.uid)
            put("actuador", comando.actuador.name)
            put("valor", comando.valor)
            put("fecha", comando.fecha)
            put("fase", fase.name)
        }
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
                "Campo de texto invalido."
            )
    }

    private fun deserializar(
        contenido: String
    ): ResultadoLectura.Pendiente {

        val objeto = JSONObject(contenido)

        val version =
            enteroEstricto(objeto, "version")

        val campos =
            objeto.keys().asSequence().toSet()

        val fase = when (version) {

            VERSION_ALMACEN_ANTERIOR.toLong() -> {

                require(
                    campos == camposVersionAnterior
                )

                FasePublicacion.INCIERTO
            }

            VERSION_ALMACEN.toLong() -> {

                require(
                    campos == camposEsperados
                )

                FasePublicacion.valueOf(
                    textoEstricto(objeto, "fase")
                )
            }

            else -> throw IllegalArgumentException(
                "Version de almacenamiento no reconocida."
            )
        }

        val valor = enteroEstricto(
            objeto,
            "valor"
        )

        require(
            valor in
                Int.MIN_VALUE.toLong()..
                    Int.MAX_VALUE.toLong()
        )

        val comando = ProtocoloWifiIoT.Comando(

            id = enteroEstricto(objeto, "id"),

            dispositivoId = textoEstricto(
                objeto,
                "dispositivoId"
            ),

            uid = textoEstricto(objeto, "uid"),

            actuador = ProtocoloWifiIoT.Actuador.valueOf(
                textoEstricto(objeto, "actuador")
            ),

            valor = valor.toInt(),

            fecha = enteroEstricto(objeto, "fecha")
        )

        require(comando.esValido())

        return ResultadoLectura.Pendiente(
            comando,
            fase
        )
    }

    private fun leerInternamente(): ResultadoLectura {

        return try {

            // V7.32.49 - LECTURA CONSERVADORA
            for (sufijo in listOf(".bak", ".new")) {
                val auxiliar = java.io.File(
                    archivoBase.path + sufijo
                )

                try {
                    android.system.Os.lstat(
                        auxiliar.absolutePath
                    )

                    throw IllegalStateException(
                        "Persistencia local ambigua."
                    )
                } catch (error: android.system.ErrnoException) {
                    if (
                        error.errno !=
                        android.system.OsConstants.ENOENT
                    ) {
                        throw error
                    }
                }
            }

            val contenido = java.io.FileInputStream(
                archivoBase
            ).use { entrada ->

                val buffer = ByteArray(1024)

                val acumulado = ByteArrayOutputStream()

                while (true) {

                    val cantidad = entrada.read(buffer)

                    if (cantidad == -1) {
                        break
                    }

                    require(
                        acumulado.size() + cantidad <=
                            TAMANO_MAXIMO_BYTES
                    )

                    acumulado.write(
                        buffer,
                        0,
                        cantidad
                    )
                }

                val datos = acumulado.toByteArray()

                require(
                    datos.isNotEmpty() &&
                        datos.size <= TAMANO_MAXIMO_BYTES
                )

                datos.toString(Charsets.UTF_8)
            }

            deserializar(contenido)

        } catch (_: FileNotFoundException) {

            val respaldo = File(
                archivoBase.path + ".bak"
            )

            val temporal = File(
                archivoBase.path + ".new"
            )

            val ausenciaVerificada = try {

                val directorio = archivoBase.parentFile
                    ?: throw IllegalStateException(
                        "Directorio local no disponible."
                    )

                Os.stat(directorio.absolutePath)

                listOf(
                    archivoBase,
                    respaldo,
                    temporal
                ).all { candidato ->

                    try {

                        Os.lstat(candidato.absolutePath)

                        false

                    } catch (error: ErrnoException) {

                        if (error.errno == OsConstants.ENOENT) {

                            true

                        } else {

                            throw error
                        }
                    }
                }

            } catch (_: Exception) {

                false
            }

            if (!ausenciaVerificada) {

                ResultadoLectura.Error(
                    "No fue posible recuperar el registro local."
                )

            } else {

                ResultadoLectura.Vacio
            }

        } catch (_: Exception) {

            ResultadoLectura.Error(
                "Registro local invalido o inaccesible."
            )
        }
    }

    fun leer(): ResultadoLectura {

        return synchronized(bloqueo) {

            leerInternamente()
        }
    }

    fun guardar(
        comando: ProtocoloWifiIoT.Comando
    ): ResultadoOperacion {

        return guardarInternamente(
            comando,
            FasePublicacion.INCIERTO
        )
    }

    fun guardarSinPublicar(
        comando: ProtocoloWifiIoT.Comando
    ): ResultadoOperacion {

        return guardarInternamente(
            comando,
            FasePublicacion.GUARDADO
        )
    }

    private fun guardarInternamente(
        comando: ProtocoloWifiIoT.Comando,
        fase: FasePublicacion
    ): ResultadoOperacion {

        return synchronized(bloqueo) {

            if (!comando.esValido()) {

                return@synchronized ResultadoOperacion.Error(
                    "Comando WiFi invalido."
                )
            }

            when (val existente = leerInternamente()) {

                is ResultadoLectura.Error -> {

                    return@synchronized ResultadoOperacion.Error(
                        existente.mensaje
                    )
                }

                is ResultadoLectura.Pendiente -> {

                    return@synchronized ResultadoOperacion.Error(
                        "Existe un comando pendiente. " +
                            "Reconciliar antes de publicar."
                    )
                }

                ResultadoLectura.Vacio -> Unit
            }

            escribirRegistro(comando, fase)
        }
    }

    private fun sincronizarDirectorio() {

        val directorio = archivoBase.parentFile
            ?: throw IllegalStateException(
                "Directorio local no disponible."
            )

        val descriptor = Os.open(
            directorio.absolutePath,
            OsConstants.O_RDONLY,
            0
        )

        try {

            val estado = Os.fstat(descriptor)

            check(OsConstants.S_ISDIR(estado.st_mode)) {
                "El descriptor local no corresponde a un directorio."
            }

            Os.fsync(descriptor)

        } finally {

            Os.close(descriptor)
        }
    }

    private fun escribirRegistro(
        comando: ProtocoloWifiIoT.Comando,
        fase: FasePublicacion
    ): ResultadoOperacion {

        check(Thread.holdsLock(bloqueo))

        var salida: FileOutputStream? = null

        return try {

            require(comando.esValido())

            val datos = serializar(comando, fase)
                .toString()
                .toByteArray(Charsets.UTF_8)

            require(
                datos.isNotEmpty() &&
                    datos.size <= TAMANO_MAXIMO_BYTES
            )

            val flujo = archivo.startWrite()

            salida = flujo

            flujo.write(datos)

            flujo.flush()

            flujo.fd.sync()

            archivo.finishWrite(flujo)

            salida = null

            sincronizarDirectorio()

            val verificacion = leerInternamente()

            if (
                verificacion is ResultadoLectura.Pendiente &&
                verificacion.comando == comando &&
                verificacion.fase == fase
            ) {

                ResultadoOperacion.Correcto

            } else {

                ResultadoOperacion.Error(
                    "No se pudo verificar el registro persistente."
                )
            }

        } catch (_: Exception) {

            salida?.let { flujo ->

                try {

                    archivo.failWrite(flujo)

                } catch (_: Exception) {

                    // Conservar el estado incierto.
                }
            }

            ResultadoOperacion.Error(
                "No fue posible confirmar la escritura local."
            )
        }
    }

    private fun transicionPermitida(
        actual: FasePublicacion,
        nueva: FasePublicacion
    ): Boolean {

        return when (actual) {

            FasePublicacion.GUARDADO ->

                nueva == FasePublicacion.PUBLICACION_INICIADA

            FasePublicacion.PUBLICACION_INICIADA ->

                nueva == FasePublicacion.PUBLICADO ||
                    nueva == FasePublicacion.INCIERTO

            FasePublicacion.PUBLICADO ->

                nueva == FasePublicacion.INCIERTO

            FasePublicacion.INCIERTO -> false
        }
    }

    fun transicionar(
        comando: ProtocoloWifiIoT.Comando,
        faseEsperada: FasePublicacion,
        nuevaFase: FasePublicacion
    ): ResultadoOperacion {

        return synchronized(bloqueo) {

            if (!comando.esValido()) {

                return@synchronized ResultadoOperacion.Error(
                    "Comando WiFi invalido."
                )
            }

            if (!transicionPermitida(faseEsperada, nuevaFase)) {

                return@synchronized ResultadoOperacion.Error(
                    "Transicion de publicacion no autorizada."
                )
            }

            when (val existente = leerInternamente()) {

                ResultadoLectura.Vacio -> {

                    ResultadoOperacion.Error(
                        "No existe un comando pendiente."
                    )
                }

                is ResultadoLectura.Error -> {

                    ResultadoOperacion.Error(
                        existente.mensaje
                    )
                }

                is ResultadoLectura.Pendiente -> {

                    if (existente.comando != comando) {

                        return@synchronized ResultadoOperacion.Error(
                            "Identidad del comando no coincidente."
                        )
                    }

                    if (existente.fase != faseEsperada) {

                        return@synchronized ResultadoOperacion.Error(
                            "Fase persistente no coincidente."
                        )
                    }

                    escribirRegistro(
                        comando,
                        nuevaFase
                    )
                }
            }
        }
    }

    fun eliminar(
        comando: ProtocoloWifiIoT.Comando
    ): ResultadoOperacion {

        return eliminarInternamente(
            comando,
            setOf(
                FasePublicacion.PUBLICADO,
            )
        )
    }

    fun eliminarSinPublicar(
        comando: ProtocoloWifiIoT.Comando
    ): ResultadoOperacion {

        return eliminarInternamente(
            comando,
            setOf(FasePublicacion.GUARDADO)
        )
    }

    private fun eliminarInternamente(
        comando: ProtocoloWifiIoT.Comando,
        fasesPermitidas: Set<FasePublicacion>
    ): ResultadoOperacion {

        return synchronized(bloqueo) {

            if (!comando.esValido()) {

                return@synchronized ResultadoOperacion.Error(
                    "Comando WiFi invalido."
                )
            }

            when (val existente = leerInternamente()) {

                ResultadoLectura.Vacio -> {

                    ResultadoOperacion.Error(
                        "No existe un registro pendiente verificable."
                    )
                }

                is ResultadoLectura.Error -> {

                    ResultadoOperacion.Error(
                        existente.mensaje
                    )
                }

                is ResultadoLectura.Pendiente -> {

                    if (existente.comando != comando) {

                        return@synchronized ResultadoOperacion.Error(
                            "Identidad del comando no coincidente."
                        )
                    }

                    if (existente.fase !in fasesPermitidas) {

                        return@synchronized ResultadoOperacion.Error(
                            "Fase persistente no autorizada para eliminar."
                        )
                    }

                    try {

                        android.system.Os.remove(archivoBase.absolutePath)

                        sincronizarDirectorio()

                        if (
                            leerInternamente() ==
                                ResultadoLectura.Vacio
                        ) {

                            ResultadoOperacion.Correcto

                        } else {

                            ResultadoOperacion.Error(
                                "No se pudo verificar la eliminacion."
                            )
                        }

                    } catch (_: Exception) {

                        ResultadoOperacion.Error(
                            "Eliminacion local no confirmada."
                        )
                    }
                }
            }
        }
    }
}
