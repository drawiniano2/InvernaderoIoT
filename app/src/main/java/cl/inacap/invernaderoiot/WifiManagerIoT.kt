package cl.inacap.invernaderoiot

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ValueEventListener

// =====================================================
// INVERNADERO IoT - VERSION 7.32.39
// ETAPA 05.2.6 - INSTANCIA UNICA WIFI
// =====================================================

class WifiManagerIoT private constructor(
    private val database: FirebaseDatabase,
    private val auth: FirebaseAuth,
    context: Context
) {

    companion object {

        private var instancia: WifiManagerIoT? = null

        @Synchronized
        fun obtenerInstancia(
            database: FirebaseDatabase,
            auth: FirebaseAuth,
            context: Context
        ): WifiManagerIoT {

            check(
                Looper.myLooper() == Looper.getMainLooper()
            ) {
                "El gestor WiFi requiere el hilo principal."
            }

            val existente = instancia

            if (existente != null) {

                check(
                    existente.database === database &&
                        existente.auth === auth
                ) {
                    "Configuracion Firebase WiFi incompatible."
                }

                return existente
            }

            return WifiManagerIoT(
                database,
                auth,
                context.applicationContext
            ).also {
                instancia = it
            }
        }

        private val ejecutorAlmacenWifi =
            Executors.newSingleThreadExecutor()
    }

    private val almacenComandoWifi =
        AlmacenComandoWifi(context.applicationContext)

    // V7.32.69 - ALMACENAMIENTO DE AUDITORIA WIFI

    private val almacenAuditoriaWifi =
        AlmacenAuditoriaWifi(context.applicationContext)

    private var almacenamientoEnCurso = false

    private var almacenamientoBloqueado = false

    private var recuperacionLocalCompletada = false

    private var recuperacionLocalEnCurso = false

    private var generacionRecuperacionLocal = 0L

    private data class RecuperacionLocalAplazada(
        val uid: String,
        val cicloSesion: Long,
        val onError: (String) -> Unit
    )

    private var recuperacionLocalAplazada:
        RecuperacionLocalAplazada? = null

    private var reanudacionLocalProgramada = false

    // Bloqueo temporal hasta integrar la eliminacion
    // segura y la reconciliacion persistente.
    private val persistenciaOperativa = true

    private val verificadorConfirmacionWifi =
        VerificadorConfirmacionWifi()

    private val ejecutorVerificacionWifi =
        ThreadPoolExecutor(
            0,
            1,
            30L,
            TimeUnit.SECONDS,
            SynchronousQueue<Runnable>(),
            ThreadPoolExecutor.AbortPolicy()
        )

    private val tiempoMaximoVerificacionWifiMs =
        15000L

    private var tareaLimiteVerificacionWifi:
        Runnable? = null

    private var verificacionWifiEnCurso = false

    private var generacionVerificacionWifi = 0L

    private var referencia: DatabaseReference? = null

    private var listener: ValueEventListener? = null

    private var generacion = 0L

    private var ultimaTelemetriaWifi: ProtocoloWifiIoT.Telemetria? = null

    private var ultimaRecepcionMonotonicaMs: Long? = null

    private var edadInicialTelemetriaMs: Long? = null

    private var uidTelemetria: String? = null

    // =================================================
    // U3.02.7.3 - BUSQUEDA DE DISPOSITIVOS ESP32
    // =================================================

    data class DispositivoEsp32Encontrado(
        val dispositivoId: String,
        val nombre: String,
        val versionProtocolo: Long
    )

    private var generacionBusquedaEsp32 = 0L

    fun buscarDispositivosEsp32(
        uid: String,
        rol: String,
        onResultado: (List<DispositivoEsp32Encontrado>) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        val busqueda = ++generacionBusquedaEsp32

        if (
            rol != "administrador" ||
            !sesionWifiVigente(uid)
        ) {
            onError("Busqueda no autorizada.")
            return
        }

        if (!conexionFirebaseDisponible()) {
            onError("Firebase no disponible.")
            return
        }

        val ciclo = generacionSesionWifi

        fun contextoVigente(): Boolean {
            return busqueda == generacionBusquedaEsp32 &&
                correspondeSesionWifi(uid, ciclo)
        }

        database.reference
            .child(ProtocoloWifiIoT.RAIZ)
            .child(ProtocoloWifiIoT.NODO_DISPOSITIVOS)
            .get()
            .addOnCompleteListener { tarea ->

                if (!contextoVigente()) {
                    return@addOnCompleteListener
                }

                if (
                    !tarea.isSuccessful ||
                    !conexionFirebaseDisponible()
                ) {
                    onError("No fue posible consultar los ESP32.")
                    return@addOnCompleteListener
                }

                val snapshot = tarea.result

                if (snapshot == null) {
                    onError("Respuesta de dispositivos no disponible.")
                    return@addOnCompleteListener
                }

                val dispositivos = snapshot.children.mapNotNull { nodo ->

                    val id = nodo.key
                        ?: return@mapNotNull null

                    val nombre = nodo.child("nombre").value
                        as? String ?: return@mapNotNull null

                    val activo = nodo.child("activo").value
                        as? Boolean ?: return@mapNotNull null

                    val version = nodo.child("versionProtocolo").value
                        as? Long ?: return@mapNotNull null

                    if (
                        !ProtocoloWifiIoT.identificadorValido(id) ||
                        nombre.isBlank() ||
                        nombre.length > 100 ||
                        !activo ||
                        version != ProtocoloWifiIoT.VERSION_PROTOCOLO.toLong()
                    ) {
                        return@mapNotNull null
                    }

                    DispositivoEsp32Encontrado(
                        dispositivoId = id,
                        nombre = nombre,
                        versionProtocolo = version
                    )

                }.sortedBy { it.nombre.lowercase() }

                onResultado(dispositivos)
            }
    }

    // U3.02.7.3.4 - DISPONIBILIDAD INDIVIDUAL ESP32

    enum class DisponibilidadEsp32 {
        DISPONIBLE,
        FUERA_DE_LINEA,
        NO_VERIFICADO
    }

    fun consultarDisponibilidadEsp32(
        uid: String,
        dispositivoId: String,
        onResultado: (DisponibilidadEsp32) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        if (
            !sesionWifiVigente(uid) ||
            !conexionFirebaseDisponible() ||
            !ProtocoloWifiIoT.identificadorValido(dispositivoId)
        ) {
            onResultado(DisponibilidadEsp32.NO_VERIFICADO)
            return
        }

        val ciclo = generacionSesionWifi
        val busqueda = generacionBusquedaEsp32

        database.reference
            .child(ProtocoloWifiIoT.RAIZ)
            .child(ProtocoloWifiIoT.NODO_ESTADO)
            .child(dispositivoId)
            .get()
            .addOnCompleteListener { tarea ->

                if (
                    !correspondeSesionWifi(uid, ciclo) ||
                    busqueda != generacionBusquedaEsp32
                ) {
                    return@addOnCompleteListener
                }

                if (
                    !tarea.isSuccessful ||
                    !conexionFirebaseDisponible()
                ) {
                    onResultado(DisponibilidadEsp32.NO_VERIFICADO)
                    return@addOnCompleteListener
                }

                val snapshot = tarea.result

                val estado = snapshot?.let {
                    interpretarEstadoEsp32(it, dispositivoId)
                }

                val ahora = ahoraServidorMs()

                if (estado == null || ahora == null) {
                    onResultado(DisponibilidadEsp32.NO_VERIFICADO)
                    return@addOnCompleteListener
                }

                if (estado.fecha - ahora > toleranciaTelemetriaWifiMs) {
                    onResultado(DisponibilidadEsp32.NO_VERIFICADO)
                    return@addOnCompleteListener
                }

                val edad =
                    (ahora - estado.fecha).coerceAtLeast(0L)

                val disponible =
                    estado.conectado &&
                    edad < ProtocoloWifiIoT.TIEMPO_SIN_COMUNICACION_MS

                onResultado(
                    if (disponible) {
                        DisponibilidadEsp32.DISPONIBLE
                    } else {
                        DisponibilidadEsp32.FUERA_DE_LINEA
                    }
                )
            }
    }

    // U3.02.7.5.3 - PROTECCION DEL CAMBIO DE ESP32
    fun puedeCambiarDispositivoEsp32(
        uid: String,
        rol: String,
        dispositivoActual: String
    ): Boolean {

        exigirHiloPrincipalWifi()

        if (
            rol != "administrador" ||
            !sesionWifiVigente(uid) ||
            !conexionFirebaseDisponible() ||
            !persistenciaOperativa ||
            !recuperacionLocalCompletada ||
            recuperacionLocalEnCurso ||
            almacenamientoEnCurso ||
            almacenamientoBloqueado ||
            envioEnCurso ||
            existeComandoPendiente() ||
            existeResultadoIncierto()
        ) {
            return false
        }

        if (dispositivoActual.isBlank()) {
            return true
        }

        if (
            !telemetriaWifiVigente(dispositivoActual) ||
            !estadoEsp32Vigente(dispositivoActual)
        ) {
            return false
        }

        val datos = ultimaTelemetriaWifi ?: return false

        return datos.dispositivoId == dispositivoActual &&
            !datos.ventilador &&
            !datos.bomba &&
            datos.segundosRiego == 0
    }

    fun cancelarBusquedaEsp32() {
        exigirHiloPrincipalWifi()
        generacionBusquedaEsp32 += 1L
    }

    private fun invalidarTelemetriaWifi() {

        ultimaTelemetriaWifi = null
        ultimaRecepcionMonotonicaMs = null
        edadInicialTelemetriaMs = null
        uidTelemetria = null
    }

    private fun registrarTelemetriaVigente(
        datos: ProtocoloWifiIoT.Telemetria,
        uid: String
    ): Boolean {

        if (
            auth.currentUser?.uid != uid ||
            !conexionFirebaseDisponible()
        ) {
            return false
        }

        val ahora = ahoraServidorMs()
            ?: return false

        if (datos.fecha - ahora > toleranciaTelemetriaWifiMs) {
            return false
        }

        val edad = (ahora - datos.fecha).coerceAtLeast(0L)

        if (
            edad >= ProtocoloWifiIoT.TIEMPO_SIN_COMUNICACION_MS
        ) {
            return false
        }

        val anterior = ultimaTelemetriaWifi

        if (
            anterior != null &&
            anterior.dispositivoId == datos.dispositivoId &&
            datos.fecha <= anterior.fecha
        ) {
            return false
        }

        ultimaTelemetriaWifi = datos

        ultimaRecepcionMonotonicaMs =
            SystemClock.elapsedRealtime()

        edadInicialTelemetriaMs = edad

        uidTelemetria = uid

        return true
    }

    fun telemetriaWifiVigente(
        dispositivoId: String
    ): Boolean {

        exigirHiloPrincipalWifi()

        if (!conexionFirebaseDisponible()) {
            return false
        }

        val datos = ultimaTelemetriaWifi
            ?: return false

        val recepcion = ultimaRecepcionMonotonicaMs
            ?: return false

        val edadInicial = edadInicialTelemetriaMs
            ?: return false

        val uid = uidTelemetria
            ?: return false

        if (
            datos.dispositivoId != dispositivoId ||
            auth.currentUser?.uid != uid
        ) {
            return false
        }

        val ahora = ahoraServidorMs()
            ?: return false

        if (datos.fecha - ahora > toleranciaTelemetriaWifiMs) {
            return false
        }

        val transcurrido =
            SystemClock.elapsedRealtime() - recepcion

        val limite =
            ProtocoloWifiIoT.TIEMPO_SIN_COMUNICACION_MS

        return transcurrido >= 0L &&
            edadInicial + transcurrido < limite &&
            ahora - datos.fecha < limite
    }

    fun iniciarRecepcion(
        dispositivoId: String,
        uid: String,
        onTelemetria: (ProtocoloWifiIoT.Telemetria) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()


        require(
            ProtocoloWifiIoT.identificadorValido(
                dispositivoId
            )
        ) {
            "Identificador de dispositivo invalido."
        }

        check(
            uid.isNotBlank() &&
                auth.currentUser?.uid == uid
        ) {
            "Sesion no autorizada."
        }

        if (!sesionWifiVigente(uid)) {
            onError("Sesion WiFi no iniciada.")
            return
        }

        detenerRecepcion()

        val cicloSesion = generacionSesionWifi

        val sesion = generacion

        val nuevaReferencia = database.reference
            .child(ProtocoloWifiIoT.RAIZ)
            .child(ProtocoloWifiIoT.NODO_TELEMETRIA)
            .child(dispositivoId)

        val nuevoListener = object : ValueEventListener {

            override fun onDataChange(
                snapshot: DataSnapshot
            ) {

                if (
                    sesion != generacion ||
                    !correspondeSesionWifi(uid, cicloSesion)
                ) {
                    return
                }

                if (auth.currentUser?.uid != uid) {
                    detenerRecepcion()
                    onError("Sesion finalizada.")
                    return
                }

                if (!snapshot.exists()) {

                    invalidarTelemetriaWifi()

                    onError("Telemetria no disponible.")

                    return
                }

                val datos = interpretarTelemetria(
                    snapshot,
                    dispositivoId
                )

                if (datos == null) {

                    invalidarTelemetriaWifi()

                    onError("Telemetria WiFi invalida.")

                    return
                }

                if (!registrarTelemetriaVigente(datos, uid)) {

                    // U3 - DUPLICADO IDENTICO SIN RENOVAR VIGENCIA
                    if (
                        ultimaTelemetriaWifi == datos &&
                        uidTelemetria == uid &&
                        telemetriaWifiVigente(dispositivoId)
                    ) {
                        onTelemetria(datos)
                        return
                    }

                    android.util.Log.w(
                        "IOT_DIAG_WIFI",
                        "Lectura rechazada. EdadMs=" +
                            ahoraServidorMs()?.let { it - datos.fecha }
                    )

                    onError(
                        "Telemetria WiFi no vigente " +
                            "o reloj no disponible."
                    )

                    return
                }

                onTelemetria(datos)
            }

            override fun onCancelled(
                error: DatabaseError
            ) {

                if (
                    sesion != generacion ||
                    !correspondeSesionWifi(uid, cicloSesion)
                ) {
                    return
                }

                detenerRecepcion()

                onError(error.message)
            }
        }

        referencia = nuevaReferencia
        listener = nuevoListener

        nuevaReferencia.addValueEventListener(
            nuevoListener
        )

        if (
            sesion == generacion &&
            correspondeSesionWifi(uid, cicloSesion) &&
            listener === nuevoListener
        ) {

            iniciarSupervisionEstadoEsp32(
                dispositivoId,
                uid,
                onError
            )
        }
    }

    private fun interpretarTelemetria(
        snapshot: DataSnapshot,
        dispositivoEsperado: String
    ): ProtocoloWifiIoT.Telemetria? {

        val dispositivoId =
            snapshot.child("dispositivoId").value
                as? String ?: return null

        if (dispositivoId != dispositivoEsperado) {
            return null
        }

        val temperatura =
            (snapshot.child("temperatura").value
                as? Number)?.toDouble() ?: return null

        val humedad =
            (snapshot.child("humedad").value
                as? Number)?.toDouble() ?: return null

        val ventilador =
            snapshot.child("ventilador").value
                as? Boolean ?: return null

        val bomba =
            snapshot.child("bomba").value
                as? Boolean ?: return null

        val segundos =
            snapshot.child("segundosRiego").value
                as? Long ?: return null

        if (
            segundos !in
                0L..ProtocoloIoT.RIEGO_MAX_SEGUNDOS.toLong()
        ) {
            return null
        }

        val fecha =
            snapshot.child("fecha").value
                as? Long ?: return null

        val datos = ProtocoloWifiIoT.Telemetria(
            dispositivoId = dispositivoId,
            temperatura = temperatura,
            humedad = humedad,
            ventilador = ventilador,
            bomba = bomba,
            segundosRiego = segundos.toInt(),
            fecha = fecha
        )

        return if (datos.esValida()) {
            datos
        } else {
            null
        }
    }

    fun detenerRecepcion() {

        exigirHiloPrincipalWifi()

        detenerSupervisionEstadoEsp32()

        invalidarTelemetriaWifi()

        generacion += 1L

        val referenciaActual = referencia
        val listenerActual = listener

        referencia = null
        listener = null

        if (
            referenciaActual != null &&
            listenerActual != null
        ) {
            referenciaActual.removeEventListener(
                listenerActual
            )
        }
    }

    // =================================================
    // ETAPA 05.2.4.3 - ENVIO DE COMANDOS WIFI
    // VERSION 7.32.39
    // =================================================

    private var envioEnCurso = false

    private var comandoPendiente: ProtocoloWifiIoT.Comando? = null

    private var generacionComando = 0L

    private val tiempoMaximoConfirmacionMs = 10000L

    private val handlerComandos = Handler(
        Looper.getMainLooper()
    )

    private var tareaTiempoEspera: Runnable? = null

    private var resultadoIncierto = false

    private fun marcarComandoIncierto(): Boolean {

        if (!existeComandoPendiente()) {
            return false
        }

        val cambioEstado = !resultadoIncierto

        resultadoIncierto = true

        cancelarTiempoEspera()

        return cambioEstado
    }

    fun existeResultadoIncierto(): Boolean {

        exigirHiloPrincipalWifi()

        return resultadoIncierto
    }

    private fun cancelarTiempoEspera() {

        tareaTiempoEspera?.let {
            handlerComandos.removeCallbacks(it)
        }

        tareaTiempoEspera = null
    }

    private fun iniciarTiempoEspera(
        comando: ProtocoloWifiIoT.Comando,
        operacion: Long,
        onError: (String) -> Unit
    ) {

        cancelarTiempoEspera()

        val cicloSesion = generacionSesionWifi

        val tarea = Runnable {

            if (
                correspondeSesionWifi(
                    comando.uid,
                    cicloSesion
                ) &&
                operacion == generacionComando &&
                correspondeComandoPendiente(comando)
            ) {

                tareaTiempoEspera = null

                resultadoIncierto = true

                if (
                    correspondeSesionWifi(
                        comando.uid,
                        cicloSesion
                    )
                ) {
                    onError(
                        "Tiempo de espera agotado. " +
                            "Resultado del comando incierto. " +
                            "No reenviar automaticamente."
                    )
                }
            }
        }

        tareaTiempoEspera = tarea

        handlerComandos.postDelayed(
            tarea,
            tiempoMaximoConfirmacionMs
        )
    }

    fun existeComandoPendiente(): Boolean {

        exigirHiloPrincipalWifi()

        return comandoPendiente != null
    }

    private fun correspondeComandoPendiente(
        comando: ProtocoloWifiIoT.Comando
    ): Boolean {

        return comandoPendiente == comando
    }

    private fun verificarConfirmacionServidor(
        comando: ProtocoloWifiIoT.Comando,
        cicloSesion: Long,
        cicloConfirmacion: Long,
        operacion: Long,
        onConfirmacion: (ProtocoloWifiIoT.Confirmacion) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        fun contextoVigente(): Boolean {

            return persistenciaOperativa &&
                correspondeSesionWifi(
                    comando.uid,
                    cicloSesion
                ) &&
                cicloConfirmacion == generacionConfirmacion &&
                operacion == generacionComando &&
                correspondeComandoPendiente(comando) &&
                listenerConfirmacion != null &&
                !envioEnCurso &&
                !almacenamientoEnCurso &&
                !almacenamientoBloqueado &&
                recuperacionLocalCompletada &&
                !recuperacionLocalEnCurso
        }

        if (!contextoVigente()) {
            return
        }

        if (verificacionWifiEnCurso) {
            return
        }

        val usuario = auth.currentUser

        val baseDatosCorrecta =
            database.reference.toString().trimEnd('/') ==
                "https://invernaderoiot-1f128-default-rtdb.firebaseio.com"

        if (
            usuario == null ||
            usuario.uid != comando.uid ||
            !baseDatosCorrecta ||
            !conexionFirebaseDisponible()
        ) {

            marcarComandoIncierto()

            detenerConfirmacion()

            onError(
                "Verificacion remota no disponible."
            )

            return
        }

        verificacionWifiEnCurso = true

        generacionVerificacionWifi++

        val verificacion = generacionVerificacionWifi

        val inicioVerificacion =
            SystemClock.elapsedRealtime()

        fun plazoVerificacionVigente(): Boolean {

            val transcurrido =
                SystemClock.elapsedRealtime() -
                    inicioVerificacion

            return transcurrido >= 0L &&
                transcurrido <
                    tiempoMaximoVerificacionWifiMs
        }

        fun finalizarConError(mensaje: String) {

            if (
                verificacion != generacionVerificacionWifi
            ) {
                return
            }

            verificacionWifiEnCurso = false

            if (!contextoVigente()) {
                return
            }

            marcarComandoIncierto()

            detenerConfirmacion()

            onError(mensaje)
        }

        val tareaLimite = Runnable {

            finalizarConError(
                "Tiempo de verificacion agotado. " +
                    "Registro local conservado."
            )
        }

        tareaLimiteVerificacionWifi = tareaLimite

        if (
            !handlerComandos.postDelayed(
                tareaLimite,
                tiempoMaximoVerificacionWifiMs
            )
        ) {

            finalizarConError(
                "No fue posible programar la verificacion."
            )

            return
        }

        try {

            usuario.getIdToken(false)
                .addOnCompleteListener { tarea ->

                    if (
                        verificacion != generacionVerificacionWifi
                    ) {
                        return@addOnCompleteListener
                    }

                    if (!contextoVigente()) {

                        verificacionWifiEnCurso = false

                        return@addOnCompleteListener
                    }

                    if (!plazoVerificacionVigente()) {

                        finalizarConError(
                            "Autenticacion fuera de plazo."
                        )

                        return@addOnCompleteListener
                    }

                    val token = if (tarea.isSuccessful) {
                        tarea.result?.token
                    } else {
                        null
                    }

                    if (token.isNullOrBlank()) {

                        finalizarConError(
                            "Autenticacion remota no disponible."
                        )

                        return@addOnCompleteListener
                    }

                    try {

                        ejecutorVerificacionWifi.execute {

                            val resultado = try {

                                verificadorConfirmacionWifi.verificar(
                                    comando,
                                    token
                                )

                            } catch (_: Exception) {

                                VerificadorConfirmacionWifi.Resultado.Incierto(
                                    "Verificacion remota interrumpida."
                                )
                            }

                            handlerComandos.post verificacionRemota@{

                                if (
                                    verificacion !=
                                        generacionVerificacionWifi
                                ) {
                                    return@verificacionRemota
                                }

                                verificacionWifiEnCurso = false

                                if (!contextoVigente()) {
                                    return@verificacionRemota
                                }

                                if (!plazoVerificacionVigente()) {

                                    finalizarConError(
                                        "Respuesta fuera de plazo. " +
                                            "Registro local conservado."
                                    )

                                    return@verificacionRemota
                                }

                                when (resultado) {

                                    is VerificadorConfirmacionWifi.Resultado.Verificado -> {

                                        resolverComandoPersistente(
                                            comando,
                                            resultado.confirmacion,
                                            cicloSesion,
                                            operacion,
                                            onConfirmacion,
                                            onError
                                        )
                                    }

                                    VerificadorConfirmacionWifi.Resultado.SinConfirmacion -> {

                                        finalizarConError(
                                            "Confirmacion no encontrada en servidor. " +
                                                "Registro local conservado."
                                        )
                                    }

                                    is VerificadorConfirmacionWifi.Resultado.Incierto -> {

                                        finalizarConError(
                                            resultado.mensaje +
                                                " Registro local conservado."
                                        )
                                    }
                                }
                            }
                        }

                    } catch (_: Exception) {

                        finalizarConError(
                            "No fue posible iniciar la verificacion."
                        )
                    }
                }

        } catch (_: Exception) {

            finalizarConError(
                "No fue posible autenticar la consulta."
            )
        }
    }

    private fun resolverComandoPersistente(
        comando: ProtocoloWifiIoT.Comando,
        confirmacion: ProtocoloWifiIoT.Confirmacion,
        cicloSesion: Long,
        operacion: Long,
        onConfirmacion: (ProtocoloWifiIoT.Confirmacion) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        if (
            !correspondeSesionWifi(
                comando.uid,
                cicloSesion
            ) ||
            operacion != generacionComando ||
            !correspondeComandoPendiente(comando)
        ) {
            return
        }

        if (
            !persistenciaOperativa ||
            almacenamientoEnCurso ||
            almacenamientoBloqueado ||
            !recuperacionLocalCompletada ||
            recuperacionLocalEnCurso ||
            envioEnCurso
        ) {

            marcarComandoIncierto()

            detenerConfirmacion()

            onError(
                "Resolucion persistente no disponible."
            )

            return
        }

        val ahoraVerificado = ahoraServidorMs()

        if (
            !conexionFirebaseDisponible() ||
            ahoraVerificado == null ||
            !confirmacion.esValida() ||
            confirmacion.comandoId != comando.id ||
            confirmacion.dispositivoId != comando.dispositivoId ||
            confirmacion.fecha < comando.fecha ||
            confirmacion.fecha - ahoraVerificado > toleranciaTelemetriaWifiMs
        ) {

            marcarComandoIncierto()

            detenerConfirmacion()

            onError(
                "Confirmacion no verificable. " +
                    "Registro local conservado."
            )

            return
        }

        if (
            confirmacion.resultado ==
                ProtocoloWifiIoT.ResultadoComando.ERROR
        ) {

            marcarComandoIncierto()

            detenerConfirmacion()

            onError(
                "El dispositivo informa ERROR. " +
                    "Resultado incierto. " +
                    "No reenviar automaticamente."
            )

            return
        }

        val resultadoDefinitivo = when (
            confirmacion.resultado
        ) {

            ProtocoloWifiIoT.ResultadoComando.EJECUTADO,
            ProtocoloWifiIoT.ResultadoComando.RECHAZADO,
            ProtocoloWifiIoT.ResultadoComando.EXPIRADO -> true

            ProtocoloWifiIoT.ResultadoComando.ERROR -> false
        }

        if (!resultadoDefinitivo) {

            marcarComandoIncierto()

            detenerConfirmacion()

            return
        }

        detenerConfirmacion()

        cancelarTiempoEspera()

        resultadoIncierto = true

        almacenamientoEnCurso = true

        try {

            ejecutorAlmacenWifi.execute {

                val resultado = try {

                    // V7.32.69 - AUDITORIA ANTES DE RESOLUCION

                    val registro = RegistroAuditoriaWifi(
                        comando = comando,
                        confirmacion = confirmacion
                    )

                    if (!registro.resultadoDefinitivo()) {

                        AlmacenComandoWifi.ResultadoOperacion.Error(
                            "Evidencia de auditoria no definitiva."
                        )

                    } else {

                        when (
                            val auditoria =
                                almacenAuditoriaWifi.guardar(registro)
                        ) {

                            AlmacenAuditoriaWifi.ResultadoOperacion.Correcto -> {

                                almacenComandoWifi.eliminar(comando)
                            }

                            is AlmacenAuditoriaWifi.ResultadoOperacion.Error -> {

                                AlmacenComandoWifi.ResultadoOperacion.Error(
                                    "Auditoria WiFi no verificada: " +
                                        auditoria.mensaje
                                )
                            }
                        }
                    }

                } catch (_: Exception) {

                    AlmacenComandoWifi.ResultadoOperacion.Error(
                        "Error de eliminacion local."
                    )
                }

                handlerComandos.post resolucion@{

                    almacenamientoEnCurso = false
                    programarReanudacionLocal()

                    if (
                        operacion != generacionComando ||
                        !correspondeComandoPendiente(comando)
                    ) {

                        almacenamientoBloqueado = true

                        recuperacionLocalCompletada = false

                        return@resolucion
                    }

                    when (resultado) {

                        AlmacenComandoWifi.ResultadoOperacion.Correcto -> {

                            resolverComandoPendiente(comando)

                            if (
                                correspondeSesionWifi(
                                    comando.uid,
                                    cicloSesion
                                )
                            ) {

                                almacenamientoBloqueado = false

                                onConfirmacion(confirmacion)

                            } else {

                                recuperacionLocalCompletada = false

                                almacenamientoBloqueado = true
                            }
                        }

                        is AlmacenComandoWifi.ResultadoOperacion.Error -> {

                            resultadoIncierto = true

                            almacenamientoBloqueado = true

                            recuperacionLocalCompletada = false

                            if (
                                correspondeSesionWifi(
                                    comando.uid,
                                    cicloSesion
                                )
                            ) {

                                onError(
                                    "Resolucion local o auditoria no verificada. " +
                                        "Nuevos comandos bloqueados."
                                )
                            }
                        }
                    }
                }
            }

        } catch (_: Exception) {

            almacenamientoEnCurso = false
            programarReanudacionLocal()

            almacenamientoBloqueado = true

            recuperacionLocalCompletada = false

            resultadoIncierto = true

            if (
                correspondeSesionWifi(
                    comando.uid,
                    cicloSesion
                )
            ) {

                onError(
                    "No fue posible iniciar la resolucion local."
                )
            }
        }
    }

    private fun resolverComandoPendiente(
        comando: ProtocoloWifiIoT.Comando
    ) {

        if (!correspondeComandoPendiente(comando)) {
            return
        }

        cancelarTiempoEspera()

        generacionComando += 1L
        envioEnCurso = false
        comandoPendiente = null
        resultadoIncierto = false
    }

    // V7.32.50 - SEGURIDAD GLOBAL DE COMANDOS

    fun recuperacionSeguraParaControl(uid: String): Boolean {

        exigirHiloPrincipalWifi()

        return sesionWifiVigente(uid) &&
            recuperacionLocalCompletada &&
            !recuperacionLocalEnCurso &&
            !almacenamientoEnCurso &&
            !almacenamientoBloqueado &&
            !envioEnCurso &&
            !existeComandoPendiente() &&
            !existeResultadoIncierto()
    }

    fun disponibleParaNuevoComando(
        dispositivoId: String,
        rol: String
    ): Boolean {

        exigirHiloPrincipalWifi()

        if (
            rol != "administrador" &&
            rol != "operador"
        ) {
            return false
        }

        if (
            !ProtocoloWifiIoT.identificadorValido(
                dispositivoId
            )
        ) {
            return false
        }

        return conexionFirebaseDisponible() &&
            relojServidorDisponible() &&
            estadoEsp32Vigente(dispositivoId) &&
            telemetriaWifiVigente(dispositivoId) &&
            persistenciaOperativa &&
            recuperacionLocalCompletada &&
            !recuperacionLocalEnCurso &&
            !almacenamientoEnCurso &&
            !almacenamientoBloqueado &&
            !envioEnCurso &&
            !existeComandoPendiente() &&
            !existeResultadoIncierto()
    }

    fun enviarComando(
        comando: ProtocoloWifiIoT.Comando,
        rol: String,
        ahoraServidorMs: Long,
        onPublicado: (Long) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        if (auth.currentUser?.uid != comando.uid) {
            onError("Sesion no autorizada.")
            return
        }

        if (rol != "administrador" &&
            rol != "operador"
        ) {
            onError("Rol no autorizado.")
            return
        }

        if (!comando.esValido()) {
            onError("Comando WiFi invalido.")
            return
        }

        if (!conexionFirebaseDisponible()) {
            onError("Firebase sin conexion.")
            return
        }

        val ahoraVerificado = ahoraServidorMs()

        if (ahoraVerificado == null) {
            onError("Reloj del servidor no disponible.")
            return
        }

        if (!comando.vigente(ahoraServidorMs) ||
            !comando.vigente(ahoraVerificado)
        ) {
            onError("Comando WiFi expirado o fuera de vigencia.")
            return
        }

        if (!recuperacionLocalCompletada) {

            onError(
                "Recuperacion local de comandos pendiente."
            )

            return
        }

        if (almacenamientoBloqueado) {

            onError(
                "Almacenamiento local bloqueado. " +
                    "Requiere revision."
            )

            return
        }

        if (almacenamientoEnCurso) {

            onError(
                "Existe una operacion de almacenamiento activa."
            )

            return
        }

        if (envioEnCurso || existeComandoPendiente()) {
            onError("Existe un comando WiFi pendiente.")
            return
        }

        if (existeResultadoIncierto()) {
            onError("Existe una operacion WiFi sin resolver.")
            return
        }

        if (!estadoEsp32Vigente(comando.dispositivoId)) {

            onError(
                "ESP32 desconectado o sin estado vigente. " +
                    "Comando no publicado."
            )

            return
        }

        if (!telemetriaWifiVigente(comando.dispositivoId)) {

            onError(
                "Dispositivo WiFi sin telemetria vigente. " +
                    "Comando no publicado."
            )

            return
        }

        if (
            !disponibleParaNuevoComando(
                comando.dispositivoId,
                rol
            )
        ) {

            onError(
                "Canal WiFi no disponible para nuevos comandos."
            )

            return
        }

        val referenciaComando = database.reference
            .child(ProtocoloWifiIoT.RAIZ)
            .child(ProtocoloWifiIoT.NODO_COMANDOS)
            .child(comando.dispositivoId)
            .child(comando.id.toString())

        val datos = mapOf<String, Any>(
            "id" to comando.id,
            "dispositivoId" to comando.dispositivoId,
            "uid" to comando.uid,
            "actuador" to comando.actuador.name,
            "valor" to comando.valor,
            "fecha" to comando.fecha
        )

        if (!sesionWifiVigente(comando.uid)) {
            onError("Sesion WiFi no vigente.")
            return
        }

        val cicloSesion = generacionSesionWifi

        generacionComando += 1L

        val operacion = generacionComando

        comandoPendiente = comando
        envioEnCurso = true
        resultadoIncierto = false
        almacenamientoEnCurso = true

        fun operacionVigente(): Boolean {

            return operacion == generacionComando &&
                correspondeComandoPendiente(comando)
        }

        fun sesionVigente(): Boolean {

            return correspondeSesionWifi(
                comando.uid,
                cicloSesion
            )
        }

        fun condicionesPublicacionValidas(): Boolean {

            val ahora = ahoraServidorMs()

            return persistenciaOperativa &&
                operacionVigente() &&
                sesionVigente() &&
                envioEnCurso &&
                !resultadoIncierto &&
                !almacenamientoBloqueado &&
                recuperacionLocalCompletada &&
                !recuperacionLocalEnCurso &&
                ahora != null &&
                comando.vigente(ahora) &&
                conexionFirebaseDisponible() &&
                estadoEsp32Vigente(comando.dispositivoId) &&
                telemetriaWifiVigente(comando.dispositivoId)
        }

        fun finalizarSinPublicacion(
            mensaje: String,
            bloquearAlmacenamiento: Boolean
        ) {

            almacenamientoEnCurso = false

            if (!operacionVigente()) {

                almacenamientoBloqueado = true
                recuperacionLocalCompletada = false
                resultadoIncierto = true

                programarReanudacionLocal()

                return
            }

            envioEnCurso = false

            marcarComandoIncierto()

            if (bloquearAlmacenamiento) {

                almacenamientoBloqueado = true

                recuperacionLocalCompletada = false
            }

            programarReanudacionLocal()

            if (sesionVigente()) {

                onError(mensaje)
            }
        }

        fun persistirResultadoPublicacion(
            publicado: Boolean,
            mensaje: String
        ) {

            if (!operacionVigente()) {

                almacenamientoBloqueado = true
                recuperacionLocalCompletada = false
                resultadoIncierto = true

                return
            }

            almacenamientoEnCurso = true

            if (!publicado) {
                almacenamientoBloqueado = true
                recuperacionLocalCompletada = false
                resultadoIncierto = true
            }

            val faseDestino = if (publicado) {

                AlmacenComandoWifi.FasePublicacion.PUBLICADO

            } else {

                AlmacenComandoWifi.FasePublicacion.INCIERTO
            }

            try {

                ejecutorAlmacenWifi.execute {

                    val resultado = try {

                        almacenComandoWifi.transicionar(
                            comando,
                            AlmacenComandoWifi.FasePublicacion.PUBLICACION_INICIADA,
                            faseDestino
                        )

                    } catch (_: Exception) {

                        AlmacenComandoWifi.ResultadoOperacion.Error(
                            "Resultado de publicacion no persistido."
                        )
                    }

                    handlerComandos.post resultadoPublicacion@{

                        almacenamientoEnCurso = false

                        if (!operacionVigente()) {

                            almacenamientoBloqueado = true
                            recuperacionLocalCompletada = false
                            resultadoIncierto = true

                            programarReanudacionLocal()

                            return@resultadoPublicacion
                        }

                        if (
                            resultado is
                                AlmacenComandoWifi.ResultadoOperacion.Error
                        ) {

                            finalizarSinPublicacion(
                                "Resultado remoto no persistido. " +
                                    "Nuevos comandos bloqueados.",
                                true
                            )

                            return@resultadoPublicacion
                        }

                        envioEnCurso = false

                        programarReanudacionLocal()

                        if (!sesionVigente()) {

                            marcarComandoIncierto()

                            return@resultadoPublicacion
                        }

                        if (!publicado) {

                            marcarComandoIncierto()

                            onError(mensaje)

                            return@resultadoPublicacion
                        }

                        if (!resultadoIncierto) {

                            onPublicado(comando.id)
                        }
                    }
                }

            } catch (_: Exception) {

                finalizarSinPublicacion(
                    "No fue posible persistir el resultado remoto.",
                    true
                )
            }
        }

        fun publicarComandoVerificado() {

            if (!condicionesPublicacionValidas()) {

                almacenamientoBloqueado = true
                recuperacionLocalCompletada = false
                resultadoIncierto = true


                finalizarSinPublicacion(
                    "Intencion persistida. Publicacion no iniciada. " +
                        "Registro local conservado.",
                    false
                )

                return
            }

            iniciarTiempoEspera(
                comando,
                operacion,
                onError
            )

            try {

                referenciaComando.setValue(datos) { error, _ ->

                    if (error != null) {

                        persistirResultadoPublicacion(
                            false,
                            "Publicacion no confirmada. " +
                                "Registro local conservado."
                        )

                    } else {

                        persistirResultadoPublicacion(
                            true,
                            ""
                        )
                    }
                }

            } catch (_: Exception) {

                persistirResultadoPublicacion(
                    false,
                    "Publicacion WiFi incierta. " +
                        "No reenviar automaticamente."
                )
            }
        }

        fun persistirIntencionPublicacion() {

            if (!condicionesPublicacionValidas()) {

                finalizarSinPublicacion(
                    "Comando guardado pero no publicado.",
                    false
                )

                return
            }

            almacenamientoEnCurso = true

            try {

                ejecutorAlmacenWifi.execute {

                    val resultado = try {

                        almacenComandoWifi.transicionar(
                            comando,
                            AlmacenComandoWifi.FasePublicacion.GUARDADO,
                            AlmacenComandoWifi.FasePublicacion.PUBLICACION_INICIADA
                        )

                    } catch (_: Exception) {

                        AlmacenComandoWifi.ResultadoOperacion.Error(
                            "Intencion de publicacion no persistida."
                        )
                    }

                    handlerComandos.post intencionPublicacion@{

                        almacenamientoEnCurso = false

                        if (
                            resultado is
                                AlmacenComandoWifi.ResultadoOperacion.Error
                        ) {

                            finalizarSinPublicacion(
                                "Publicacion bloqueada: " +
                                    resultado.mensaje,
                                true
                            )

                            return@intencionPublicacion
                        }

                        publicarComandoVerificado()
                    }
                }

            } catch (_: Exception) {

                finalizarSinPublicacion(
                    "No fue posible persistir la intencion.",
                    true
                )
            }
        }

        try {

            ejecutorAlmacenWifi.execute {

                val resultado = try {

                    almacenComandoWifi.guardarSinPublicar(comando)

                } catch (_: Exception) {

                    AlmacenComandoWifi.ResultadoOperacion.Error(
                        "Error de almacenamiento local."
                    )
                }

                handlerComandos.post almacenamiento@{

                    almacenamientoEnCurso = false

                    if (
                        resultado is
                            AlmacenComandoWifi.ResultadoOperacion.Error
                    ) {

                        finalizarSinPublicacion(
                            "Publicacion bloqueada: " +
                                resultado.mensaje,
                            true
                        )

                        return@almacenamiento
                    }

                    persistirIntencionPublicacion()
                }
            }

        } catch (_: Exception) {

            finalizarSinPublicacion(
                "No fue posible iniciar el almacenamiento local.",
                true
            )
        }
    }

    // =================================================
    // ETAPA 05.2.4.4 - CONFIRMACIONES WIFI
    // VERSION 7.32.39
    // =================================================

    private var referenciaConfirmacion: DatabaseReference? = null

    private var listenerConfirmacion: ValueEventListener? = null

    private var generacionConfirmacion = 0L

    fun escucharConfirmacion(
        comando: ProtocoloWifiIoT.Comando,
        onConfirmacion: (ProtocoloWifiIoT.Confirmacion) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        if (!comando.esValido()) {
            onError("Comando WiFi invalido.")
            return
        }

        if (auth.currentUser?.uid != comando.uid) {
            onError("Sesion no autorizada.")
            return
        }

        if (!correspondeComandoPendiente(comando)) {
            onError("El comando no corresponde a la operacion pendiente.")
            return
        }

        if (envioEnCurso) {
            onError("La publicacion del comando sigue en curso.")
            return
        }

        if (
            !persistenciaOperativa ||
            !recuperacionLocalCompletada ||
            recuperacionLocalEnCurso ||
            almacenamientoEnCurso ||
            almacenamientoBloqueado
        ) {

            onError(
                "Reconciliacion persistente no disponible."
            )

            return
        }

        if (listenerConfirmacion != null) {
            onError("Ya existe una escucha de confirmacion activa.")
            return
        }

        if (!sesionWifiVigente(comando.uid)) {
            onError("Sesion WiFi no vigente.")
            return
        }

        detenerConfirmacion()

        val cicloSesion = generacionSesionWifi

        val sesion = generacionConfirmacion
        val operacion = generacionComando

        val nuevaReferencia = database.reference
            .child(ProtocoloWifiIoT.RAIZ)
            .child(ProtocoloWifiIoT.NODO_CONFIRMACIONES)
            .child(comando.dispositivoId)
            .child(comando.id.toString())

        val nuevoListener = object : ValueEventListener {

            override fun onDataChange(
                snapshot: DataSnapshot
            ) {

                if (
                    !correspondeSesionWifi(
                        comando.uid,
                        cicloSesion
                    ) ||
                    sesion != generacionConfirmacion ||
                    operacion != generacionComando ||
                    !correspondeComandoPendiente(comando)
                ) {
                    return
                }

                if (auth.currentUser?.uid != comando.uid) {

                    marcarComandoIncierto()

                    detenerConfirmacion()

                    onError("Sesion finalizada.")

                    return
                }

                if (!snapshot.exists()) {
                    return
                }

                val confirmacion = interpretarConfirmacion(
                    snapshot,
                    comando
                )

                if (confirmacion == null) {

                    resultadoIncierto = true

                    cancelarTiempoEspera()

                    detenerConfirmacion()

                    onError(
                        "Confirmacion WiFi invalida. " +
                            "Resultado incierto."
                    )

                    return
                }

                verificarConfirmacionServidor(
                    comando,
                    cicloSesion,
                    sesion,
                    operacion,
                    onConfirmacion,
                    onError
                )
            }

            override fun onCancelled(
                error: DatabaseError
            ) {

                if (
                    !correspondeSesionWifi(
                        comando.uid,
                        cicloSesion
                    ) ||
                    sesion != generacionConfirmacion ||
                    operacion != generacionComando ||
                    !correspondeComandoPendiente(comando)
                ) {
                    return
                }

                resultadoIncierto = true

                cancelarTiempoEspera()

                detenerConfirmacion()

                onError(
                    "Escucha de confirmacion cancelada: " +
                        error.message +
                        ". Resultado incierto."
                )
            }
        }

        referenciaConfirmacion = nuevaReferencia
        listenerConfirmacion = nuevoListener

        nuevaReferencia.addValueEventListener(
            nuevoListener
        )
    }

    private fun interpretarConfirmacion(
        snapshot: DataSnapshot,
        comando: ProtocoloWifiIoT.Comando
    ): ProtocoloWifiIoT.Confirmacion? {

        val comandoId =
            snapshot.child("comandoId").value
                as? Long ?: return null

        val dispositivoId =
            snapshot.child("dispositivoId").value
                as? String ?: return null

        val resultadoTexto =
            snapshot.child("resultado").value
                as? String ?: return null

        val fecha =
            snapshot.child("fecha").value
                as? Long ?: return null

        if (
            comandoId != comando.id ||
            dispositivoId != comando.dispositivoId ||
            snapshot.key != comando.id.toString() ||
            fecha < comando.fecha
        ) {
            return null
        }

        val resultado = try {

            ProtocoloWifiIoT.ResultadoComando.valueOf(
                resultadoTexto
            )

        } catch (_: IllegalArgumentException) {

            return null
        }

        val confirmacion = ProtocoloWifiIoT.Confirmacion(
            comandoId = comandoId,
            dispositivoId = dispositivoId,
            resultado = resultado,
            fecha = fecha
        )

        return if (confirmacion.esValida()) {
            confirmacion
        } else {
            null
        }
    }

    fun detenerConfirmacion() {

        exigirHiloPrincipalWifi()

        generacionConfirmacion += 1L

        generacionVerificacionWifi++

        tareaLimiteVerificacionWifi?.let {
            handlerComandos.removeCallbacks(it)
        }

        tareaLimiteVerificacionWifi = null

        verificacionWifiEnCurso = false

        val referenciaActual = referenciaConfirmacion
        val listenerActual = listenerConfirmacion

        referenciaConfirmacion = null
        listenerConfirmacion = null

        if (
            referenciaActual != null &&
            listenerActual != null
        ) {
            referenciaActual.removeEventListener(
                listenerActual
            )
        }
    }

    // =================================================
    // ETAPA 05.2.4.5.1 - CONEXION Y RELOJ WIFI
    // VERSION 7.32.39
    // =================================================

    private var conectadoFirebase = false

    private var horaBaseServidorMs: Long? = null

    private var horaBaseMonotonicaMs: Long? = null

    private var generacionReloj = 0L

    private fun invalidarRelojServidor() {

        horaBaseServidorMs = null

        horaBaseMonotonicaMs = null

        invalidarTelemetriaWifi()

        invalidarEstadoEsp32()
    }

    private fun detenerEscuchaReloj() {

        generacionReloj += 1L

        invalidarRelojServidor()

        val referenciaActual = referenciaReloj

        val listenerActual = listenerReloj

        referenciaReloj = null

        listenerReloj = null

        if (
            referenciaActual != null &&
            listenerActual != null
        ) {
            referenciaActual.removeEventListener(
                listenerActual
            )
        }
    }

    private var uidSupervision: String? = null

    private var generacionConexion = 0L

    private var referenciaConexion: DatabaseReference? = null

    private var referenciaReloj: DatabaseReference? = null

    private var listenerConexion: ValueEventListener? = null

    private var listenerReloj: ValueEventListener? = null

    private fun iniciarEscuchaReloj(
        uid: String,
        sesion: Long,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        if (
            sesion != generacionConexion ||
            !conexionFirebaseDisponible() ||
            auth.currentUser?.uid != uid
        ) {
            return
        }

        if (!sesionWifiVigente(uid)) {
            return
        }

        detenerEscuchaReloj()

        val cicloSesion = generacionSesionWifi

        val ciclo = generacionReloj

        val refReloj = database.getReference(
            ".info/serverTimeOffset"
        )

        val nuevoListener = object : ValueEventListener {

            override fun onDataChange(
                snapshot: DataSnapshot
            ) {

                if (
                    !correspondeSesionWifi(uid, cicloSesion) ||
                    sesion != generacionConexion ||
                    ciclo != generacionReloj ||
                    !conexionFirebaseDisponible() ||
                    auth.currentUser?.uid != uid
                ) {
                    return
                }

                val desfase =
                    (snapshot.value as? Number)?.toLong()

                if (desfase == null) {

                    invalidarRelojServidor()

                    marcarComandoIncierto()

                    onError("Desfase del servidor no disponible.")

                    return
                }

                val horaEstimada =
                    System.currentTimeMillis() + desfase

                if (horaEstimada <= 0L) {

                    invalidarRelojServidor()

                    marcarComandoIncierto()

                    onError("Referencia temporal invalida.")

                    return
                }

                horaBaseServidorMs = horaEstimada

                horaBaseMonotonicaMs =
                    SystemClock.elapsedRealtime()
            }

            override fun onCancelled(
                error: DatabaseError
            ) {

                if (
                    !correspondeSesionWifi(uid, cicloSesion) ||
                    sesion != generacionConexion ||
                    ciclo != generacionReloj ||
                    auth.currentUser?.uid != uid
                ) {
                    return
                }

                detenerEscuchaReloj()

                marcarComandoIncierto()

                onError(
                    "Escucha del reloj cancelada: " +
                        error.message
                )
            }
        }

        referenciaReloj = refReloj

        listenerReloj = nuevoListener

        refReloj.addValueEventListener(
            nuevoListener
        )
    }

    fun iniciarSupervisionConexion(
        uid: String,
        onConexion: (Boolean) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()


        if (
            uid.isBlank() ||
            auth.currentUser?.uid != uid
        ) {
            onError("Sesion no autorizada.")
            return
        }

        if (!sesionWifiVigente(uid)) {
            onError("Sesion WiFi no iniciada.")
            return
        }

        detenerSupervisionConexion()

        val cicloSesion = generacionSesionWifi

        uidSupervision = uid

        val sesion = generacionConexion

        val refConexion = database.getReference(
            ".info/connected"
        )

        val nuevoListenerConexion = object : ValueEventListener {

            override fun onDataChange(
                snapshot: DataSnapshot
            ) {

                if (
                    sesion != generacionConexion ||
                    !correspondeSesionWifi(uid, cicloSesion)
                ) {
                    return
                }

                if (auth.currentUser?.uid != uid) {
                    return
                }

                val conexionAnterior = conectadoFirebase

                conectadoFirebase =
                    snapshot.value as? Boolean ?: false

                val comandoAfectado =
                    if (!conectadoFirebase) {

                        detenerEscuchaReloj()

                        marcarComandoIncierto()

                    } else {

                        if (
                            !conexionAnterior ||
                            listenerReloj == null
                        ) {

                            iniciarEscuchaReloj(
                                uid,
                                sesion,
                                onError
                            )
                        }

                        false
                    }

                if (
                    sesion != generacionConexion ||
                    !correspondeSesionWifi(uid, cicloSesion)
                ) {
                    return
                }

                onConexion(conectadoFirebase)

                if (
                    comandoAfectado &&
                    sesion == generacionConexion &&
                    correspondeSesionWifi(uid, cicloSesion) &&
                    existeResultadoIncierto()
                ) {
                    onError(
                        "Conexion Firebase interrumpida. " +
                            "Resultado del comando incierto. " +
                            "No reenviar automaticamente."
                    )
                }
            }

            override fun onCancelled(
                error: DatabaseError
            ) {

                if (
                    sesion != generacionConexion ||
                    !correspondeSesionWifi(uid, cicloSesion)
                ) {
                    return
                }

                detenerSupervisionConexion()

                val cicloCancelacion = generacionConexion

                if (!correspondeSesionWifi(uid, cicloSesion)) {
                    return
                }

                onConexion(false)

                if (
                    cicloCancelacion == generacionConexion &&
                    correspondeSesionWifi(uid, cicloSesion)
                ) {
                    onError(error.message)
                }
            }
        }

        referenciaConexion = refConexion

        listenerConexion = nuevoListenerConexion

        refConexion.addValueEventListener(
            nuevoListenerConexion
        )
    }

    fun conexionFirebaseDisponible(): Boolean {

        exigirHiloPrincipalWifi()

        val uid = uidSupervision ?: return false

        return conectadoFirebase &&
            sesionWifiVigente(uid)
    }

    // U3.02.7.5.8.4 - TOLERANCIA TEMPORAL EXPERIMENTAL
    private val toleranciaTelemetriaWifiMs = 250L

    fun ahoraServidorMs(): Long? {

        exigirHiloPrincipalWifi()

        if (!conexionFirebaseDisponible()) {
            return null
        }

        val horaBase = horaBaseServidorMs
            ?: return null

        val baseMonotonica = horaBaseMonotonicaMs
            ?: return null

        val transcurrido =
            SystemClock.elapsedRealtime() - baseMonotonica

        if (transcurrido < 0L) {
            return null
        }

        return horaBase + transcurrido
    }

    fun relojServidorDisponible(): Boolean {

        exigirHiloPrincipalWifi()

        return ahoraServidorMs() != null
    }

    fun detenerSupervisionConexion() {

        exigirHiloPrincipalWifi()

        invalidarTelemetriaWifi()

        marcarComandoIncierto()

        generacionConexion += 1L

        conectadoFirebase = false
        uidSupervision = null

        detenerEscuchaReloj()

        val refConexion = referenciaConexion

        val actualConexion = listenerConexion

        referenciaConexion = null

        listenerConexion = null

        if (
            refConexion != null &&
            actualConexion != null
        ) {
            refConexion.removeEventListener(
                actualConexion
            )
        }

    }

    // =================================================
    // ETAPA 05.2.4.5.5.2 - RECONCILIACION WIFI
    // VERSION 7.32.39
    // =================================================

    fun reconciliarComandoPendiente(
        onConfirmacion: (ProtocoloWifiIoT.Confirmacion) -> Unit,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        val comando = comandoPendiente

        if (comando == null) {
            onError("No existe un comando pendiente.")
            return
        }

        if (auth.currentUser?.uid != comando.uid) {
            onError("Sesion no autorizada.")
            return
        }

        if (!conexionFirebaseDisponible()) {
            onError("Firebase sin conexion.")
            return
        }

        if (!relojServidorDisponible()) {
            onError("Reloj del servidor no disponible.")
            return
        }

        if (!resultadoIncierto) {
            onError("El comando mantiene una operacion activa.")
            return
        }

        if (
            !persistenciaOperativa ||
            !recuperacionLocalCompletada ||
            recuperacionLocalEnCurso ||
            almacenamientoEnCurso ||
            almacenamientoBloqueado
        ) {

            onError(
                "Almacenamiento local pendiente de revision."
            )

            return
        }

        if (!sesionWifiVigente(comando.uid)) {

            onError("Sesion WiFi no vigente.")

            return
        }

        if (envioEnCurso) {
            onError(
                "Publicacion original aun pendiente. " +
                    "No reenviar el comando."
            )
            return
        }

        val cicloSesion = generacionSesionWifi

        val operacion = generacionComando

        detenerConfirmacion()

        val cicloConfirmacionEsperado =
            generacionConfirmacion + 1L

        escucharConfirmacion(
            comando,
            onConfirmacion,
            onError
        )

        if (
            correspondeSesionWifi(
                comando.uid,
                cicloSesion
            ) &&
            operacion == generacionComando &&
            cicloConfirmacionEsperado == generacionConfirmacion &&
            listenerConfirmacion != null &&
            correspondeComandoPendiente(comando) &&
            !almacenamientoEnCurso &&
            !almacenamientoBloqueado &&
            !envioEnCurso
        ) {

            iniciarTiempoEspera(
                comando,
                operacion,
                onError
            )
        }
    }

    // =================================================
    // ETAPA 05.2.4.5.5.3 - LIBERACION DE RECURSOS WIFI
    // VERSION 7.32.39
    // =================================================

    fun liberarRecursos() {

        exigirHiloPrincipalWifi()

        finalizarSesionWifi()
    }

    fun requiereReconciliacion(): Boolean {

        exigirHiloPrincipalWifi()

        return existeComandoPendiente() &&
            existeResultadoIncierto()
    }


    // =================================================
    // ETAPA 05.2.5.2.2 - SUPERVISION ESTADO ESP32
    // VERSION 7.32.39
    // =================================================

    private data class EstadoEsp32(
        val dispositivoId: String,
        val conectado: Boolean,
        val versionProtocolo: Long,
        val fecha: Long
    )

    private var ultimoEstadoEsp32: EstadoEsp32? = null

    private var recepcionEstadoMonotonicaMs: Long? = null

    private var edadInicialEstadoMs: Long? = null

    private var uidEstadoEsp32: String? = null

    private var referenciaEstadoEsp32: DatabaseReference? = null

    private var listenerEstadoEsp32: ValueEventListener? = null

    private var generacionEstadoEsp32 = 0L

    private fun invalidarEstadoEsp32() {

        ultimoEstadoEsp32 = null

        recepcionEstadoMonotonicaMs = null

        edadInicialEstadoMs = null

        uidEstadoEsp32 = null
    }

    private fun interpretarEstadoEsp32(
        snapshot: DataSnapshot,
        dispositivoEsperado: String
    ): EstadoEsp32? {

        if (!snapshot.exists()) {
            return null
        }

        if (snapshot.key != dispositivoEsperado) {
            return null
        }

        val dispositivoId =
            snapshot.child("dispositivoId").value
                as? String ?: return null

        val conectado =
            snapshot.child("conectado").value
                as? Boolean ?: return null

        val version =
            snapshot.child("versionProtocolo").value
                as? Long ?: return null

        val fecha =
            snapshot.child("fecha").value
                as? Long ?: return null

        if (
            dispositivoId != dispositivoEsperado ||
            !ProtocoloWifiIoT.identificadorValido(dispositivoId) ||
            version != ProtocoloWifiIoT.VERSION_PROTOCOLO.toLong() ||
            fecha <= 0L
        ) {
            return null
        }

        return EstadoEsp32(
            dispositivoId = dispositivoId,
            conectado = conectado,
            versionProtocolo = version,
            fecha = fecha
        )
    }

    private fun registrarEstadoEsp32(
        estado: EstadoEsp32,
        uid: String
    ): Boolean {

        if (
            auth.currentUser?.uid != uid ||
            !conexionFirebaseDisponible()
        ) {
            return false
        }

        val ahora = ahoraServidorMs()
            ?: return false

        if (estado.fecha - ahora > toleranciaTelemetriaWifiMs) {
            return false
        }

        val edad = (ahora - estado.fecha).coerceAtLeast(0L)

        if (
            edad >=
                ProtocoloWifiIoT.TIEMPO_SIN_COMUNICACION_MS
        ) {
            return false
        }

        val anterior = ultimoEstadoEsp32

        if (
            anterior != null &&
            anterior.dispositivoId == estado.dispositivoId &&
            estado.fecha <= anterior.fecha
        ) {
            return false
        }

        ultimoEstadoEsp32 = estado

        recepcionEstadoMonotonicaMs =
            SystemClock.elapsedRealtime()

        edadInicialEstadoMs = edad

        uidEstadoEsp32 = uid

        return true
    }

    fun estadoEsp32Vigente(
        dispositivoId: String
    ): Boolean {

        exigirHiloPrincipalWifi()

        if (!conexionFirebaseDisponible()) {
            return false
        }

        val estado = ultimoEstadoEsp32
            ?: return false

        val recepcion = recepcionEstadoMonotonicaMs
            ?: return false

        val edadInicial = edadInicialEstadoMs
            ?: return false

        val uid = uidEstadoEsp32
            ?: return false

        if (
            estado.dispositivoId != dispositivoId ||
            !estado.conectado ||
            estado.versionProtocolo !=
                ProtocoloWifiIoT.VERSION_PROTOCOLO.toLong() ||
            auth.currentUser?.uid != uid
        ) {
            return false
        }

        val ahora = ahoraServidorMs()
            ?: return false

        if (estado.fecha - ahora > toleranciaTelemetriaWifiMs) {
            return false
        }

        val transcurrido =
            SystemClock.elapsedRealtime() - recepcion

        val limite =
            ProtocoloWifiIoT.TIEMPO_SIN_COMUNICACION_MS

        return transcurrido >= 0L &&
            edadInicial + transcurrido < limite &&
            ahora - estado.fecha < limite
    }

    private fun iniciarSupervisionEstadoEsp32(
        dispositivoId: String,
        uid: String,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        if (
            !ProtocoloWifiIoT.identificadorValido(dispositivoId) ||
            uid.isBlank() ||
            auth.currentUser?.uid != uid
        ) {
            onError("Supervision ESP32 no autorizada.")
            return
        }

        if (!sesionWifiVigente(uid)) {
            onError("Sesion WiFi no vigente.")
            return
        }

        detenerSupervisionEstadoEsp32()

        val cicloSesion = generacionSesionWifi

        val sesion = generacionEstadoEsp32

        val nuevaReferencia = database.reference
            .child(ProtocoloWifiIoT.RAIZ)
            .child(ProtocoloWifiIoT.NODO_ESTADO)
            .child(dispositivoId)

        val nuevoListener = object : ValueEventListener {

            override fun onDataChange(
                snapshot: DataSnapshot
            ) {

                if (
                    sesion != generacionEstadoEsp32 ||
                    !correspondeSesionWifi(uid, cicloSesion)
                ) {
                    return
                }

                if (auth.currentUser?.uid != uid) {

                    detenerSupervisionEstadoEsp32()

                    return
                }

                val estado = interpretarEstadoEsp32(
                    snapshot,
                    dispositivoId
                )

                if (estado == null) {

                    invalidarEstadoEsp32()

                    onError("Estado ESP32 inexistente o invalido.")

                    return
                }

                if (!registrarEstadoEsp32(estado, uid)) {

                    if (!estado.conectado) {
                        invalidarEstadoEsp32()
                    }

                    return
                }

                if (!estado.conectado) {

                    onError("ESP32 informa desconexion.")
                }
            }

            override fun onCancelled(
                error: DatabaseError
            ) {

                if (
                    sesion != generacionEstadoEsp32 ||
                    !correspondeSesionWifi(uid, cicloSesion)
                ) {
                    return
                }

                detenerSupervisionEstadoEsp32()

                if (correspondeSesionWifi(uid, cicloSesion)) {

                    onError(
                        "Supervision ESP32 cancelada: " +
                            error.message
                    )
                }
            }
        }

        referenciaEstadoEsp32 = nuevaReferencia

        listenerEstadoEsp32 = nuevoListener

        nuevaReferencia.addValueEventListener(
            nuevoListener
        )
    }

    private fun detenerSupervisionEstadoEsp32() {

        generacionEstadoEsp32 += 1L

        invalidarEstadoEsp32()

        val referenciaActual = referenciaEstadoEsp32

        val listenerActual = listenerEstadoEsp32

        referenciaEstadoEsp32 = null

        listenerEstadoEsp32 = null

        if (
            referenciaActual != null &&
            listenerActual != null
        ) {
            referenciaActual.removeEventListener(
                listenerActual
            )
        }
    }


    // =================================================
    // ETAPA 05.2.5.3.2 - CICLO DE VIDA DE SESION WIFI
    // VERSION 7.32.39
    // =================================================

    private var generacionSesionWifi = 0L

    private var uidSesionWifi: String? = null

    private var sesionWifiActiva = false

    private var listenerAutenticacionWifi:
        FirebaseAuth.AuthStateListener? = null

    fun sesionWifiVigente(
        uid: String
    ): Boolean {

        exigirHiloPrincipalWifi()

        return sesionWifiActiva &&
            uid.isNotBlank() &&
            uidSesionWifi == uid &&
            auth.currentUser?.uid == uid
    }

    private fun correspondeSesionWifi(
        uid: String,
        ciclo: Long
    ): Boolean {

        return ciclo == generacionSesionWifi &&
            sesionWifiVigente(uid)
    }

    private fun detenerSupervisionAutenticacionWifi() {

        val listenerActual =
            listenerAutenticacionWifi

        listenerAutenticacionWifi = null

        if (listenerActual != null) {

            auth.removeAuthStateListener(
                listenerActual
            )
        }
    }

    private fun invalidarSesionWifi() {

        generacionSesionWifi += 1L

        generacionRecuperacionLocal += 1L

        recuperacionLocalAplazada = null

        recuperacionLocalCompletada = false

        recuperacionLocalEnCurso = false

        sesionWifiActiva = false

        uidSesionWifi = null

        detenerSupervisionAutenticacionWifi()

        marcarComandoIncierto()

        cancelarTiempoEspera()

        detenerRecepcion()

        detenerConfirmacion()

        detenerSupervisionConexion()
    }

    private fun programarReanudacionLocal() {

        exigirHiloPrincipalWifi()

        if (
            recuperacionLocalAplazada == null ||
            reanudacionLocalProgramada
        ) {
            return
        }

        reanudacionLocalProgramada = true

        val programada = handlerComandos.post {

            reanudacionLocalProgramada = false

            val solicitud =
                recuperacionLocalAplazada

            if (solicitud != null) {

                if (
                    !correspondeSesionWifi(
                        solicitud.uid,
                        solicitud.cicloSesion
                    )
                ) {

                    recuperacionLocalAplazada = null

                } else if (
                    !almacenamientoEnCurso &&
                    !envioEnCurso &&
                    !recuperacionLocalEnCurso
                ) {

                    recuperacionLocalAplazada = null

                    recuperarComandoLocal(
                        solicitud.uid,
                        solicitud.cicloSesion,
                        solicitud.onError
                    )
                }
            }
        }

        if (!programada) {

            reanudacionLocalProgramada = false

            almacenamientoBloqueado = true

            recuperacionLocalCompletada = false
        }
    }

    private fun resolverComandoNoPublicado(
        comando: ProtocoloWifiIoT.Comando,
        uid: String,
        cicloSesion: Long,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        if (
            !persistenciaOperativa ||
            comando.uid != uid ||
            !correspondeSesionWifi(uid, cicloSesion) ||
            !correspondeComandoPendiente(comando) ||
            almacenamientoEnCurso ||
            almacenamientoBloqueado ||
            recuperacionLocalEnCurso ||
            !recuperacionLocalCompletada ||
            envioEnCurso
        ) {
            return
        }

        val operacion = generacionComando

        detenerConfirmacion()

        cancelarTiempoEspera()

        almacenamientoEnCurso = true

        recuperacionLocalCompletada = false

        resultadoIncierto = true

        try {

            ejecutorAlmacenWifi.execute {

                val resultado = try {

                    almacenComandoWifi.eliminarSinPublicar(
                        comando
                    )

                } catch (_: Exception) {

                    AlmacenComandoWifi.ResultadoOperacion.Error(
                        "Resolucion local no confirmada."
                    )
                }

                handlerComandos.post resolucionLocal@{

                    almacenamientoEnCurso = false

                    if (
                        operacion != generacionComando ||
                        !correspondeComandoPendiente(comando)
                    ) {

                        almacenamientoBloqueado = true

                        recuperacionLocalCompletada = false

                        programarReanudacionLocal()

                        return@resolucionLocal
                    }

                    when (resultado) {

                        AlmacenComandoWifi.ResultadoOperacion.Correcto -> {

                            resolverComandoPendiente(comando)

                            val sesionVigente =
                                correspondeSesionWifi(
                                    uid,
                                    cicloSesion
                                )

                            almacenamientoBloqueado =
                                !sesionVigente

                            recuperacionLocalCompletada =
                                sesionVigente

                            programarReanudacionLocal()
                        }

                        is AlmacenComandoWifi.ResultadoOperacion.Error -> {

                            almacenamientoBloqueado = true

                            recuperacionLocalCompletada = false

                            resultadoIncierto = true

                            programarReanudacionLocal()

                            if (
                                correspondeSesionWifi(
                                    uid,
                                    cicloSesion
                                )
                            ) {

                                onError(
                                    "Comando no publicado: " +
                                        "resolucion local no verificada."
                                )
                            }
                        }
                    }
                }
            }

        } catch (_: Exception) {

            almacenamientoEnCurso = false

            almacenamientoBloqueado = true

            recuperacionLocalCompletada = false

            resultadoIncierto = true

            programarReanudacionLocal()

            if (
                correspondeSesionWifi(
                    uid,
                    cicloSesion
                )
            ) {

                onError(
                    "No fue posible iniciar la resolucion local."
                )
            }
        }
    }

    private fun recuperarComandoLocal(
        uid: String,
        cicloSesion: Long,
        onError: (String) -> Unit
    ) {

        exigirHiloPrincipalWifi()

        if (!correspondeSesionWifi(uid, cicloSesion)) {
            return
        }

        if (recuperacionLocalEnCurso) {
            return
        }

        recuperacionLocalCompletada = false

        if (almacenamientoEnCurso || envioEnCurso) {

            almacenamientoBloqueado = true

            recuperacionLocalAplazada =
                RecuperacionLocalAplazada(
                    uid,
                    cicloSesion,
                    onError
                )

            onError(
                "Existe una operacion WiFi anterior activa. " +
                    "Recuperacion local aplazada."
            )

            return
        }

        recuperacionLocalAplazada = null

        recuperacionLocalEnCurso = true

        generacionRecuperacionLocal += 1L

        val cicloRecuperacion =
            generacionRecuperacionLocal

        try {

            ejecutorAlmacenWifi.execute {

                val resultado = try {

                    almacenComandoWifi.leer()

                } catch (_: Exception) {

                    AlmacenComandoWifi.ResultadoLectura.Error(
                        "No fue posible leer el almacenamiento local."
                    )
                }

                handlerComandos.post recuperacion@{

                    if (
                        cicloRecuperacion !=
                            generacionRecuperacionLocal ||
                        !correspondeSesionWifi(
                            uid,
                            cicloSesion
                        )
                    ) {

                        return@recuperacion
                    }

                    recuperacionLocalEnCurso = false

                    when (resultado) {

                        AlmacenComandoWifi.ResultadoLectura.Vacio -> {

                            if (comandoPendiente != null) {

                                almacenamientoBloqueado = true

                                resultadoIncierto = true

                                onError(
                                    "Estado local inconsistente. " +
                                        "Requiere revision."
                                )

                                return@recuperacion
                            }

                            almacenamientoBloqueado = false

                            recuperacionLocalCompletada = true
                        }

                        is AlmacenComandoWifi.ResultadoLectura.Pendiente -> {

                            val recuperado = resultado.comando

                            if (recuperado.uid != uid) {

                                almacenamientoBloqueado = true

                                recuperacionLocalCompletada = false

                                onError(
                                    "Existe un registro local " +
                                        "no disponible para esta sesion."
                                )

                                return@recuperacion
                            }

                            if (
                                comandoPendiente != null &&
                                comandoPendiente != recuperado
                            ) {

                                almacenamientoBloqueado = true

                                resultadoIncierto = true

                                onError(
                                    "Conflicto de operaciones locales. " +
                                        "Requiere revision."
                                )

                                return@recuperacion
                            }

                            cancelarTiempoEspera()

                            generacionComando += 1L

                            comandoPendiente = recuperado

                            envioEnCurso = false

                            resultadoIncierto = true

                            almacenamientoBloqueado = false

                            recuperacionLocalCompletada = true

                            when (resultado.fase) {

                                AlmacenComandoWifi.FasePublicacion.GUARDADO -> {

                                    if (persistenciaOperativa) {

                                        resolverComandoNoPublicado(
                                            recuperado,
                                            uid,
                                            cicloSesion,
                                            onError
                                        )

                                    } else {

                                        almacenamientoBloqueado = true

                                        recuperacionLocalCompletada = false
                                    }
                                }

                                AlmacenComandoWifi.FasePublicacion.PUBLICADO -> {

                                    // Publicacion acreditada.
                                    // Permitir reconciliacion remota.
                                }

                                AlmacenComandoWifi.FasePublicacion.PUBLICACION_INICIADA,
                                AlmacenComandoWifi.FasePublicacion.INCIERTO -> {

                                    almacenamientoBloqueado = true
                                    recuperacionLocalCompletada = false
                                    resultadoIncierto = true

                                    onError(
                                        "Publicacion incierta. " +
                                            "Requiere revision manual."
                                    )
                                }
                            }
                        }

                        is AlmacenComandoWifi.ResultadoLectura.Error -> {

                            almacenamientoBloqueado = true

                            recuperacionLocalCompletada = false

                            onError(
                                "Recuperacion local bloqueada. " +
                                    "Requiere revision."
                            )
                        }
                    }
                }
            }

        } catch (_: Exception) {

            recuperacionLocalEnCurso = false

            recuperacionLocalCompletada = false

            almacenamientoBloqueado = true

            if (correspondeSesionWifi(uid, cicloSesion)) {

                onError(
                    "No fue posible iniciar la recuperacion local."
                )
            }
        }
    }

    fun iniciarSesionWifi(
        uid: String,
        onError: (String) -> Unit
    ): Boolean {

        exigirHiloPrincipalWifi()

        if (
            uid.isBlank() ||
            auth.currentUser?.uid != uid
        ) {

            onError("Sesion WiFi no autorizada.")

            return false
        }

        invalidarSesionWifi()

        uidSesionWifi = uid

        sesionWifiActiva = true

        val ciclo = generacionSesionWifi

        val nuevoListener =
            FirebaseAuth.AuthStateListener { firebaseAuth ->

                if (ciclo == generacionSesionWifi) {

                    if (
                        !sesionWifiActiva ||
                        uidSesionWifi != uid ||
                        firebaseAuth.currentUser?.uid != uid
                    ) {

                        invalidarSesionWifi()
                    }
                }
            }

        listenerAutenticacionWifi = nuevoListener

        auth.addAuthStateListener(
            nuevoListener
        )

        if (correspondeSesionWifi(uid, ciclo)) {

            recuperarComandoLocal(
                uid,
                ciclo,
                onError
            )
        }

        return correspondeSesionWifi(
            uid,
            ciclo
        )
    }

    fun finalizarSesionWifi() {

        exigirHiloPrincipalWifi()

        invalidarSesionWifi()
    }


    // =================================================
    // ETAPA 05.2.5.3.4R.2 - AISLAMIENTO DE SESION
    // VERSION 7.32.39
    // =================================================

    private fun exigirHiloPrincipalWifi() {

        check(
            Looper.myLooper() ==
                Looper.getMainLooper()
        ) {
            "El gestor WiFi requiere el hilo principal."
        }
    }

}
