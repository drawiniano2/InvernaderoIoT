package cl.inacap.invernaderoiot

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream

// V7.32.58 - INCERTIDUMBRE BLUETOOTH PERSISTENTE

internal class AlmacenIncertidumbreBluetooth(
    context: Context
) {

    // V7.32.62 - INSTANCIA CENTRALIZADA

    companion object {

        @Volatile
        private var instancia:
            AlmacenIncertidumbreBluetooth? = null

        @Synchronized
        fun obtenerInstancia(
            context: Context
        ): AlmacenIncertidumbreBluetooth {

            return instancia ?:
                AlmacenIncertidumbreBluetooth(
                    context.applicationContext
                ).also {
                    instancia = it
                }
        }
    }

    enum class Actuador {
        VENTILADOR,
        BOMBA
    }

    sealed interface Resultado {

        data object Vacio : Resultado

        data class Pendiente(
            val id: Long
        ) : Resultado

        data object Incierto : Resultado
    }

    private val directorio =
        context.applicationContext.noBackupFilesDir

    private fun archivoBase(
        actuador: Actuador
    ): File {

        val nombre = when (actuador) {
            Actuador.VENTILADOR ->
                "bluetooth_ventilador_pendiente.dat"

            Actuador.BOMBA ->
                "bluetooth_bomba_pendiente.dat"
        }

        return File(directorio, nombre)
    }

    private fun existe(
        archivo: File
    ): Boolean {

        return try {

            Os.lstat(archivo.absolutePath)
            true

        } catch (error: ErrnoException) {

            if (error.errno == OsConstants.ENOENT) {
                false
            } else {
                throw error
            }
        }
    }

    private fun sincronizarDirectorio() {

        val descriptor = Os.open(
            directorio.absolutePath,
            OsConstants.O_RDONLY,
            0
        )

        try {

            check(
                OsConstants.S_ISDIR(
                    Os.fstat(descriptor).st_mode
                )
            )

            Os.fsync(descriptor)

        } finally {
            Os.close(descriptor)
        }
    }

    @Synchronized
    fun leer(
        actuador: Actuador
    ): Resultado {

        return try {

            val base = archivoBase(actuador)

            val temporal = File(
                base.absolutePath + ".new"
            )

            val respaldo = File(
                base.absolutePath + ".bak"
            )

            if (
                existe(temporal) ||
                existe(respaldo)
            ) {
                return Resultado.Incierto
            }

            if (!existe(base)) {
                return Resultado.Vacio
            }

            val contenido =
                base.inputStream().use { entrada ->
                    val datos = ByteArray(64)
                    var total = 0

                    while (total < datos.size) {

                        val cantidad = entrada.read(
                            datos,
                            total,
                            datos.size - total
                        )

                        if (cantidad < 0) {
                            break
                        }

                        total += cantidad
                    }

                    if (total == datos.size) {
                        return Resultado.Incierto
                    }

                    String(
                        datos,
                        0,
                        total,
                        Charsets.UTF_8
                    )
                }

            val id =
                contenido.toLongOrNull()

            if (
                id == null ||
                id <= 0L ||
                contenido != id.toString()
            ) {
                Resultado.Incierto
            } else {
                Resultado.Pendiente(id)
            }

        } catch (error: Exception) {

            Resultado.Incierto
        }
    }

    @Synchronized
    fun registrar(
        actuador: Actuador,
        id: Long
    ): Boolean {

        if (id <= 0L) {
            return false
        }

        if (leer(actuador) != Resultado.Vacio) {
            return false
        }

        val atomico =
            AtomicFile(archivoBase(actuador))

        var salida: FileOutputStream? = null

        return try {

            val flujo = atomico.startWrite()

            salida = flujo

            flujo.write(
                id.toString().toByteArray(
                    Charsets.UTF_8
                )
            )

            flujo.flush()
            flujo.fd.sync()

            atomico.finishWrite(flujo)

            salida = null

            sincronizarDirectorio()

            leer(actuador) ==
                Resultado.Pendiente(id)

        } catch (error: Exception) {

            salida?.let { flujo ->

                runCatching {
                    atomico.failWrite(flujo)
                }
            }

            false
        }
    }

    @Synchronized
    fun resolver(
        actuador: Actuador,
        id: Long
    ): Boolean {

        if (
            leer(actuador) !=
                Resultado.Pendiente(id)
        ) {
            return false
        }

        return try {

            Os.remove(
                archivoBase(actuador).absolutePath
            )

            sincronizarDirectorio()

            leer(actuador) == Resultado.Vacio

        } catch (error: Exception) {

            false
        }
    }
}
