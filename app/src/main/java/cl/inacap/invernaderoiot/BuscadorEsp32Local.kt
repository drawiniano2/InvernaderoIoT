package cl.inacap.invernaderoiot

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

@Suppress("DEPRECATION")
class BuscadorEsp32Local(context: Context) {

    companion object {
        const val VERSION = "7.33.15"
        const val SERVICIO = "_invernadero._tcp."
    }

    data class Dispositivo(
        val nombreServicio: String,
        val ip: String,
        val puerto: Int
    )

    private val gestor = context.applicationContext
        .getSystemService(Context.NSD_SERVICE) as NsdManager

    private val principal = Handler(Looper.getMainLooper())

    private val encontrados =
        linkedMapOf<String, Dispositivo>()

    private val pendientes =
        java.util.ArrayDeque<NsdServiceInfo>()

    private val presentes = mutableSetOf<String>()

    private var listener: NsdManager.DiscoveryListener? = null

    private var buscando = false
    private var deteniendo = false
    private var resolviendo = false
    private var liberado = false
    private var generacion = 0

    private var alActualizar:
        ((List<Dispositivo>) -> Unit)? = null

    private var alEstado:
        ((String) -> Unit)? = null

    private val finalizarBusqueda = Runnable {
        detener()
    }

    fun buscar(
        actualizar: (List<Dispositivo>) -> Unit,
        estado: (String) -> Unit
    ) {

        if (
            liberado ||
            buscando ||
            deteniendo ||
            resolviendo ||
            listener != null
        ) {
            estado("Error: buscador ocupado. Intente nuevamente.")
            return
        }

        generacion++
        val ciclo = generacion

        alActualizar = actualizar
        alEstado = estado

        encontrados.clear()
        pendientes.clear()
        presentes.clear()

        buscando = true

        estado("Buscando modulos ESP32 en red local...")

        val descubrimiento =
            object : NsdManager.DiscoveryListener {

                override fun onDiscoveryStarted(tipo: String) {
                    principal.post {
                        if (
                            ciclo == generacion &&
                            buscando &&
                            !deteniendo
                        ) {
                            alEstado?.invoke(
                                "Descubrimiento mDNS activo..."
                            )
                        }
                    }
                }

                override fun onServiceFound(
                    servicio: NsdServiceInfo
                ) {
                    principal.post {

                        if (
                            ciclo != generacion ||
                            !buscando ||
                            deteniendo
                        ) return@post

                        val tipo = servicio.serviceType
                            .trimEnd('.')
                            .removeSuffix(".local")

                        if (tipo != SERVICIO.trimEnd('.')) {
                            return@post
                        }

                        if (
                            presentes.add(servicio.serviceName)
                        ) {
                            pendientes.add(servicio)
                            resolverSiguiente(ciclo)
                        }
                    }
                }

                override fun onServiceLost(
                    servicio: NsdServiceInfo
                ) {
                    principal.post {

                        if (
                            ciclo == generacion &&
                            buscando
                        ) {
                            presentes.remove(
                                servicio.serviceName
                            )

                            encontrados.remove(
                                servicio.serviceName
                            )

                            pendientes.removeAll {
                                it.serviceName ==
                                    servicio.serviceName
                            }
                        }
                    }
                }

                override fun onDiscoveryStopped(tipo: String) {
                    principal.post {

                        if (listener === this) {
                            listener = null
                            deteniendo = false
                            completar()
                        }
                    }
                }

                override fun onStartDiscoveryFailed(
                    tipo: String,
                    error: Int
                ) {
                    principal.post {

                        if (listener === this) {

                            listener = null
                            buscando = false
                            deteniendo = false

                            principal.removeCallbacks(
                                finalizarBusqueda
                            )

                            alEstado?.invoke(
                                "Error iniciando mDNS: $error"
                            )
                        }
                    }
                }

                override fun onStopDiscoveryFailed(
                    tipo: String,
                    error: Int
                ) {
                    principal.post {

                        if (listener === this) {

                            deteniendo = false
                            buscando = false

                            alEstado?.invoke(
                                "Error deteniendo mDNS: $error. " +
                                    "Reabra el panel."
                            )
                        }
                    }
                }
            }

        listener = descubrimiento

        try {

            gestor.discoverServices(
                SERVICIO,
                NsdManager.PROTOCOL_DNS_SD,
                descubrimiento
            )

            principal.postDelayed(
                finalizarBusqueda,
                10000L
            )

        } catch (error: Exception) {

            listener = null
            buscando = false

            alEstado?.invoke(
                "No se pudo iniciar la busqueda local"
            )
        }
    }

    private fun resolverSiguiente(ciclo: Int) {

        if (
            !buscando ||
            deteniendo ||
            resolviendo
        ) return

        val servicio = pendientes.poll() ?: return

        resolviendo = true

        try {

            gestor.resolveService(
                servicio,
                object : NsdManager.ResolveListener {

                    override fun onResolveFailed(
                        informacion: NsdServiceInfo,
                        error: Int
                    ) {
                        principal.post {

                            resolviendo = false

                            if (ciclo == generacion) {
                                resolverSiguiente(ciclo)
                            }
                        }
                    }

                    override fun onServiceResolved(
                        informacion: NsdServiceInfo
                    ) {
                        principal.post {

                            resolviendo = false

                            if (
                                ciclo != generacion ||
                                !buscando ||
                                deteniendo
                            ) return@post

                            val ip =
                                informacion.host?.hostAddress

                            if (
                                !ip.isNullOrBlank() &&
                                informacion.port in 1..65535 &&
                                presentes.contains(
                                    servicio.serviceName
                                )
                            ) {

                                val dispositivo = Dispositivo(
                                    nombreServicio =
                                        informacion.serviceName,
                                    ip = ip,
                                    puerto = informacion.port
                                )

                                encontrados[
                                    servicio.serviceName
                                ] = dispositivo

                                alEstado?.invoke(
                                    "${encontrados.size} modulo(s) detectado(s)"
                                )
                            }

                            resolverSiguiente(ciclo)
                        }
                    }
                }
            )

        } catch (error: Exception) {

            resolviendo = false
            resolverSiguiente(ciclo)
        }
    }

    fun detener() {

        principal.removeCallbacks(finalizarBusqueda)

        buscando = false
        generacion++

        pendientes.clear()

        val activo = listener

        if (activo == null) {
            completar()
            return
        }

        if (deteniendo) return

        deteniendo = true

        try {

            gestor.stopServiceDiscovery(activo)

        } catch (error: Exception) {

            deteniendo = false

            alEstado?.invoke(
                "Error deteniendo busqueda local. Reabra el panel."
            )
        }
    }

    private fun completar() {

        buscando = false
        deteniendo = false

        principal.removeCallbacks(finalizarBusqueda)

        if (liberado) return

        alActualizar?.invoke(
            encontrados.values.toList()
        )

        alEstado?.invoke(
            if (encontrados.isEmpty()) {
                "No se encontraron modulos ESP32"
            } else {
                "${encontrados.size} modulo(s) encontrado(s)"
            }
        )
    }

    fun liberar() {

        liberado = true

        alActualizar = null
        alEstado = null

        detener()
    }
}