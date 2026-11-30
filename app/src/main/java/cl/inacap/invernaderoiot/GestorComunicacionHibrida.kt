package cl.inacap.invernaderoiot

import android.os.Looper
import android.os.SystemClock
import com.google.firebase.auth.FirebaseAuth

// =====================================================
// INVERNADERO IoT - VERSION 7.32.41
// ETAPA 05.2.7.3 - GESTOR DE COMUNICACION HIBRIDA
// =====================================================

internal class GestorComunicacionHibrida(
    private val bluetooth: BluetoothManager,
    private val wifi: WifiManagerIoT,
    private val auth: FirebaseAuth
) {

    // V7.32.51 - SEGURIDAD GLOBAL HIBRIDA
    private val controlWifiHabilitado = false

    // V7.32.54 - COORDINACION DE COMANDOS WIFI

    fun enviarActuadorWifi(
        uid: String,
        rol: String,
        perfilAutorizado: Boolean,
        dispositivoWifiId: String,
        ultimaComunicacionBluetoothMs: Long?,
        ultimaComunicacionWifiMs: Long?,
        comandoBluetoothPendiente: Boolean,
        resultadoBluetoothIncierto: Boolean,
        bluetoothControlDisponible: Boolean,
        actuador: ProtocoloWifiIoT.Actuador,
        valor: Int,
        onPublicado: (Long) -> Unit,
        onConfirmacion: (ProtocoloWifiIoT.Confirmacion) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipal()

        if (!controlWifiHabilitado) {
            onError("Control WiFi deshabilitado.")
            return
        }

        // V7.32.70 - COORDINACION FINAL DE ORDENES WIFI

        val modoOrdenWifi = ComunicacionHibrida.Modo.WIFI

        val evaluacion = evaluar(
            uid = uid,
            rol = rol,
            perfilAutorizado = perfilAutorizado,
            modo = modoOrdenWifi,
            dispositivoWifiId = dispositivoWifiId,
            ultimaComunicacionBluetoothMs =
                ultimaComunicacionBluetoothMs,
            ultimaComunicacionWifiMs =
                ultimaComunicacionWifiMs,
            comandoBluetoothPendiente =
                comandoBluetoothPendiente,
            resultadoBluetoothIncierto =
                resultadoBluetoothIncierto,
            bluetoothControlDisponible =
                bluetoothControlDisponible
        )

        if (
            evaluacion.canalControl !=
                ComunicacionHibrida.Canal.WIFI ||
            !wifi.recuperacionSeguraParaControl(uid)
        ) {
            onError("Canal WiFi no autorizado para control.")
            return
        }

        // V7.32.57 - RELOJ VERIFICADO

        val ahoraServidorMs = wifi.ahoraServidorMs()

        if (ahoraServidorMs == null) {
            onError("Reloj del servidor no disponible.")
            return
        }

        val comando = try {

            GeneradorComandoWifi.crear(
                dispositivoId = dispositivoWifiId,
                uid = uid,
                actuador = actuador,
                valor = valor,
                ahoraServidorMs = ahoraServidorMs
            )

        } catch (error: Exception) {

            onError("No fue posible generar el comando WiFi.")
            return
        }

        wifi.enviarComando(
            comando = comando,
            rol = rol,
            ahoraServidorMs = ahoraServidorMs,
            onPublicado = { identificador ->

                onPublicado(identificador)

                wifi.escucharConfirmacion(
                    comando = comando,
                    onConfirmacion = onConfirmacion,
                    onError = onError
                )
            },
            onError = onError
        )
    }

    // V7.32.65 - DECISION CENTRALIZADA DE CONTROL

    // V7.32.72 - SELECCION DIRIGIDA
    fun seleccionarCanalParaOrden(
        uid: String,
        rol: String,
        perfilAutorizado: Boolean,
        dispositivoWifiId: String,
        ultimaComunicacionBluetoothMs: Long?,
        ultimaComunicacionWifiMs: Long?,
        comandoBluetoothPendiente: Boolean,
        resultadoBluetoothIncierto: Boolean,
        bluetoothControlDisponible: Boolean,
        modo: ComunicacionHibrida.Modo =
            ComunicacionHibrida.Modo.AUTOMATICO
    ): ComunicacionHibrida.Canal {

        exigirHiloPrincipal()

        if (
            !perfilAutorizado ||
            uid.isBlank() ||
            auth.currentUser?.uid != uid ||
            rol !in setOf("administrador", "operador") ||
            comandoBluetoothPendiente ||
            resultadoBluetoothIncierto ||
            !wifi.recuperacionSeguraParaControl(uid)
        ) {
            return ComunicacionHibrida.Canal.NINGUNO
        }

        val evaluacion = evaluar(
            uid = uid,
            rol = rol,
            perfilAutorizado = perfilAutorizado,
            modo = modo,
            dispositivoWifiId = dispositivoWifiId,
            ultimaComunicacionBluetoothMs =
                ultimaComunicacionBluetoothMs,
            ultimaComunicacionWifiMs =
                ultimaComunicacionWifiMs,
            comandoBluetoothPendiente =
                comandoBluetoothPendiente,
            resultadoBluetoothIncierto =
                resultadoBluetoothIncierto,
            bluetoothControlDisponible =
                bluetoothControlDisponible
        )

        return evaluacion.canalControl
    }

    // V7.32.70 - SELECCION CONSERVADORA DE DETENCION

    fun seleccionarCanalParaDetencion(
        uid: String,
        rol: String,
        perfilAutorizado: Boolean,
        dispositivoWifiId: String,
        canalOrigen: ComunicacionHibrida.Canal,
        ultimaComunicacionBluetoothMs: Long?,
        ultimaComunicacionWifiMs: Long?,
        comandoBluetoothPendiente: Boolean,
        resultadoBluetoothIncierto: Boolean,
        bluetoothControlDisponible: Boolean
    ): ComunicacionHibrida.Canal {

        exigirHiloPrincipal()

        if (
            !perfilAutorizado ||
            uid.isBlank() ||
            auth.currentUser?.uid != uid ||
            rol !in setOf("administrador", "operador") ||
            canalOrigen == ComunicacionHibrida.Canal.NINGUNO ||
            comandoBluetoothPendiente ||
            resultadoBluetoothIncierto ||
            !wifi.recuperacionSeguraParaControl(uid)
        ) {
            return ComunicacionHibrida.Canal.NINGUNO
        }

        val modoDetencion = when (canalOrigen) {

            ComunicacionHibrida.Canal.BLUETOOTH ->
                ComunicacionHibrida.Modo.BLUETOOTH

            ComunicacionHibrida.Canal.WIFI ->
                ComunicacionHibrida.Modo.WIFI

            ComunicacionHibrida.Canal.NINGUNO ->
                return ComunicacionHibrida.Canal.NINGUNO
        }

        val evaluacion = evaluar(
            uid = uid,
            rol = rol,
            perfilAutorizado = perfilAutorizado,
            modo = modoDetencion,
            dispositivoWifiId = dispositivoWifiId,
            ultimaComunicacionBluetoothMs =
                ultimaComunicacionBluetoothMs,
            ultimaComunicacionWifiMs =
                ultimaComunicacionWifiMs,
            comandoBluetoothPendiente =
                comandoBluetoothPendiente,
            resultadoBluetoothIncierto =
                resultadoBluetoothIncierto,
            bluetoothControlDisponible =
                bluetoothControlDisponible
        )

        return if (
            evaluacion.canalControl == canalOrigen
        ) {
            canalOrigen
        } else {
            ComunicacionHibrida.Canal.NINGUNO
        }
    }

    data class Evaluacion(
        val estado: ComunicacionHibrida.Estado,
        val canalComunicacion: ComunicacionHibrida.Canal,
        val canalControl: ComunicacionHibrida.Canal
    )

    private fun exigirHiloPrincipal() {

        check(
            Looper.myLooper() == Looper.getMainLooper()
        ) {
            "El gestor hibrido requiere el hilo principal."
        }
    }

    fun evaluar(
        uid: String,
        rol: String,
        perfilAutorizado: Boolean,
        modo: ComunicacionHibrida.Modo,
        dispositivoWifiId: String,
        ultimaComunicacionBluetoothMs: Long?,
        ultimaComunicacionWifiMs: Long?,
        comandoBluetoothPendiente: Boolean,
        resultadoBluetoothIncierto: Boolean,
        bluetoothControlDisponible: Boolean
    ): Evaluacion {

        exigirHiloPrincipal()

        val ahora = SystemClock.elapsedRealtime()

        val sesionActiva =
            perfilAutorizado &&
                uid.isNotBlank() &&
                auth.currentUser?.uid == uid

        val bluetoothConectado =
            sesionActiva &&
                bluetooth.disponible() &&
                bluetooth.tienePermisoConexion() &&
                bluetooth.habilitado() &&
                bluetooth.conectado()

        val wifiConectado =
            sesionActiva &&
                ProtocoloWifiIoT.identificadorValido(
                    dispositivoWifiId
                ) &&
                wifi.sesionWifiVigente(uid) &&
                wifi.conexionFirebaseDisponible() &&
                wifi.estadoEsp32Vigente(dispositivoWifiId) &&
                wifi.telemetriaWifiVigente(dispositivoWifiId)

        val estadoBluetooth =
            ComunicacionHibrida.EstadoCanal(
                estado = if (bluetoothConectado) {
                    ComunicacionHibrida.EstadoConexion.CONECTADO
                } else {
                    ComunicacionHibrida.EstadoConexion.DESCONECTADO
                },
                ultimaComunicacionMs =
                    if (bluetoothConectado) {
                        ultimaComunicacionBluetoothMs
                    } else {
                        null
                    }
            )

        val estadoWifi =
            ComunicacionHibrida.EstadoCanal(
                estado = if (wifiConectado) {
                    ComunicacionHibrida.EstadoConexion.CONECTADO
                } else {
                    ComunicacionHibrida.EstadoConexion.DESCONECTADO
                },
                ultimaComunicacionMs =
                    if (wifiConectado) {
                        ultimaComunicacionWifiMs
                    } else {
                        null
                    }
            )

        val comandoPendiente =
            comandoBluetoothPendiente ||
                wifi.existeComandoPendiente()

        val resultadoIncierto =
            resultadoBluetoothIncierto ||
                wifi.existeResultadoIncierto()

        val estado = ComunicacionHibrida.Estado(
            modo = modo,
            bluetooth = estadoBluetooth,
            wifi = estadoWifi,
            sesionActiva = sesionActiva,
            rol = rol,
            comandoPendiente = comandoPendiente,
            resultadoIncierto = resultadoIncierto,
            bluetoothControlDisponible =
                bluetoothConectado &&
                    bluetoothControlDisponible,
            wifiControlDisponible =
                controlWifiHabilitado &&
                    wifiConectado &&
                    wifi.disponibleParaNuevoComando(
                        dispositivoWifiId,
                        rol
                    )
        )

        return Evaluacion(
            estado = estado,
            canalComunicacion =
                ComunicacionHibrida.seleccionarCanal(
                    estado,
                    ahora
                ),
            canalControl =
                if (wifi.recuperacionSeguraParaControl(uid)) {
                    ComunicacionHibrida.canalParaNuevoComando(
                        estado,
                        ahora
                    )
                } else {
                    ComunicacionHibrida.Canal.NINGUNO
                }
        )
    }
}