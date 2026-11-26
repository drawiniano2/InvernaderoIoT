package cl.inacap.invernaderoiot

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager as AndroidBluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID

// =====================================================
// INVERNADERO IoT - VERSION 7.25.1
// ETAPA 03.2 - ADMINISTRADOR BLUETOOTH CLASICO
// =====================================================

class BluetoothManager(context: Context) {

    private val contexto = context.applicationContext

    private val administrador =
        contexto.getSystemService(
            Context.BLUETOOTH_SERVICE
        ) as? AndroidBluetoothManager

    private val adaptador: BluetoothAdapter?
        get() = administrador?.adapter

    private val uuidSPP = UUID.fromString(
        "00001101-0000-1000-8000-00805F9B34FB"
    )

    @Volatile
    private var socket: BluetoothSocket? = null

    // ETAPA 03.7.6.2.2 - SERIALIZACION BLUETOOTH
    // INVERNADERO IoT - VERSION 7.29.6

    private val mutexTransmision = Mutex()

    // =================================================
    // ETAPA 03.8.5.2 - REFUERZO DE SESIONES
    // INVERNADERO IoT - VERSION 7.30.6
    // =================================================

    @Volatile
    private var generacionConexion = 0L

    @Synchronized
    private fun iniciarSesionConexion(): Long {

        desconectar()

        return generacionConexion
    }

    @Synchronized
    private fun registrarSocket(
        generacion: Long,
        conexion: BluetoothSocket
    ): Boolean {

        if (generacion != generacionConexion) {
            return false
        }

        socket = conexion

        return true
    }

    private fun validarConexionActiva(
        conexion: BluetoothSocket
    ) {

        check(tienePermisoConexion()) {
            "Permiso Bluetooth no concedido."
        }

        check(habilitado()) {
            "Bluetooth desactivado."
        }

        if (socket !== conexion) {
            throw IOException(
                "La sesion Bluetooth ha cambiado."
            )
        }

        check(conexion.isConnected) {
            "Bluetooth desconectado."
        }
    }


    // =================================================
    // DISPONIBILIDAD Y PERMISOS
    // =================================================

    fun disponible(): Boolean {
        return adaptador != null
    }

    fun tienePermisoConexion(): Boolean {

        return if (Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.S
        ) {
            contexto.checkSelfPermission(
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            contexto.checkSelfPermission(
                Manifest.permission.BLUETOOTH
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun habilitado(): Boolean {

        if (!tienePermisoConexion()) {
            return false
        }

        return adaptador?.isEnabled == true
    }

    // =================================================
    // DISPOSITIVOS EMPAREJADOS
    // =================================================

    data class Dispositivo(
        val nombre: String,
        val direccion: String
    )

    @SuppressLint("MissingPermission")
    fun dispositivosEmparejados(): List<Dispositivo> {

        if (!tienePermisoConexion() || !habilitado()) {
            return emptyList()
        }

        return adaptador?.bondedDevices
            ?.map { dispositivo ->
                Dispositivo(
                    nombre = dispositivo.name
                        ?: "Dispositivo Bluetooth",
                    direccion = dispositivo.address
                )
            }
            ?.sortedBy { it.nombre }
            ?: emptyList()
    }

    // =================================================
    // ESTADO DE CONEXION
    // =================================================

    fun conectado(): Boolean {
        return socket?.isConnected == true
    }

    // =================================================
    // CONEXION BLUETOOTH SPP
    // =================================================

    @SuppressLint("MissingPermission")
    suspend fun conectar(
        direccion: String
    ) {

        val generacion = iniciarSesionConexion()

        var conexionCreada: BluetoothSocket? = null

        try {

            withContext(Dispatchers.IO) {

                ensureActive()

                check(tienePermisoConexion()) {
                    "Permiso Bluetooth no concedido."
                }

                check(habilitado()) {
                    "Bluetooth desactivado o no disponible."
                }

                require(
                    BluetoothAdapter.checkBluetoothAddress(
                        direccion
                    )
                ) {
                    "Direccion Bluetooth invalida."
                }

                val dispositivo =
                    adaptador?.getRemoteDevice(direccion)
                        ?: throw IOException(
                            "Adaptador Bluetooth no disponible."
                        )

                check(
                    dispositivo.bondState ==
                        BluetoothDevice.BOND_BONDED
                ) {
                    "El dispositivo debe estar emparejado."
                }

                val nuevaConexion =
                    dispositivo.createRfcommSocketToServiceRecord(
                        uuidSPP
                    )

                conexionCreada = nuevaConexion

                ensureActive()

                if (
                    !registrarSocket(
                        generacion,
                        nuevaConexion
                    )
                ) {
                    throw IOException(
                        "Intento de conexion cancelado."
                    )
                }

                nuevaConexion.connect()

                ensureActive()

                validarConexionActiva(nuevaConexion)

                check(
                    dispositivo.bondState ==
                        BluetoothDevice.BOND_BONDED
                ) {
                    "Emparejamiento Bluetooth no vigente."
                }
            }

        } catch (error: Exception) {

            conexionCreada?.let {
                cerrarSocket(it)
            }

            throw error
        }
    }

    // =================================================
    // ENVIAR INFORMACION A ARDUINO
    // =================================================

    suspend fun enviar(
        mensaje: String,
        sigueVigente: () -> Boolean = { true }
    ): Unit {

        val conexion = socket
            ?: throw IOException(
                "No existe conexion Bluetooth."
            )

        mutexTransmision.withLock {

            if (!sigueVigente()) {
                return@withLock
            }

            withContext(Dispatchers.IO) {

                try {

                    ensureActive()

                    validarConexionActiva(conexion)

                    if (!sigueVigente()) {
                        return@withContext
                    }

                    ensureActive()

                    val datos =
                        mensaje.toByteArray(Charsets.UTF_8)

                    conexion.outputStream.write(datos)

                    conexion.outputStream.flush()

                } catch (error: Exception) {

                    cerrarSocket(conexion)

                    throw error
                }
            }
        }
    }

    // =================================================
    // RECIBIR INFORMACION DESDE ARDUINO
    // =================================================

    suspend fun recibir(): ByteArray =
        withContext(Dispatchers.IO) {

            val conexion = socket
                ?: throw IOException(
                    "No existe conexion Bluetooth."
                )

            val buffer = ByteArray(1024)

            try {

                ensureActive()

                validarConexionActiva(conexion)

                val cantidad =
                    conexion.inputStream.read(buffer)

                if (cantidad <= 0) {
                    throw IOException(
                        "Conexion Bluetooth finalizada."
                    )
                }

                ensureActive()

                validarConexionActiva(conexion)

                buffer.copyOf(cantidad)

            } catch (error: Exception) {

                cerrarSocket(conexion)
                throw error
            }
        }

    // =================================================
    // CIERRE SEGURO DE LA CONEXION
    // =================================================

    @Synchronized
    private fun cerrarSocket(
        conexion: BluetoothSocket
    ) {

        if (socket === conexion) {
            socket = null
        }

        try {
            conexion.close()
        } catch (_: IOException) {
            // La conexion ya se encuentra cerrada.
        }
    }

    @Synchronized
    fun desconectar() {

        generacionConexion += 1L

        val conexion = socket

        if (conexion != null) {
            cerrarSocket(conexion)
        }
    }
}