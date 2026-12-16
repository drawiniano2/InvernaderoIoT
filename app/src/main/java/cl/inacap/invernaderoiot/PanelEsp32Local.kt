package cl.inacap.invernaderoiot

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun PanelEsp32Local() {

    val azul = Color(0xFF19375E)
    val verde = Color(0xFF168A80)
    val rojo = Color(0xFFC73532)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val buscador = remember(context) {
        BuscadorEsp32Local(context)
    }

    var buscando by remember {
        mutableStateOf(false)
    }

    var verificando by remember {
        mutableStateOf(false)
    }

    var mensaje by remember {
        mutableStateOf("Presione buscar modulos ESP32.")
    }

    var dispositivos by remember {
        mutableStateOf<List<BuscadorEsp32Local.Dispositivo>>(
            emptyList()
        )
    }

    var seleccionado by remember {
        mutableStateOf<BuscadorEsp32Local.Dispositivo?>(null)
    }

    var identidad by remember {
        mutableStateOf<VerificadorEsp32Local.Identidad?>(null)
    }

    var ipManual by remember {
        mutableStateOf("10.36.250.228")
    }

    DisposableEffect(buscador) {
        onDispose {
            buscador.liberar()
        }
    }

    fun verificar(
        dispositivo: BuscadorEsp32Local.Dispositivo
    ) {

        if (verificando || buscando) return

        seleccionado = dispositivo
        identidad = null
        verificando = true
        mensaje = "Verificando modulo ESP32..."

        scope.launch {

            try {

                val resultado =
                    VerificadorEsp32Local.verificar(dispositivo)

                identidad = resultado.identidad

                mensaje = if (resultado.correcto) {
                    "Modulo compatible. Respuesta HTTP recibida."
                } else {
                    resultado.mensaje
                }

            } finally {
                verificando = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Color(0xFFF1F4F9),
                RoundedCornerShape(12.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {

        Text(
            text = "ESP32 - RED LOCAL",
            color = azul,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium
        )

        Text(
            text = "Modo experimental - Solo lectura",
            style = MaterialTheme.typography.bodySmall,
            color = azul
        )

        Button(
            onClick = {

                buscando = true
                seleccionado = null
                identidad = null

                mensaje = "Buscando modulos en red local..."

                buscador.buscar(

                    actualizar = { encontrados ->
                        dispositivos = encontrados
                    },

                    estado = { estado ->
                        mensaje = estado

                        if (
                            estado.contains("encontrado(s)") ||
                            estado.startsWith("No se encontraron") ||
                            estado.startsWith("Error") ||
                            estado.startsWith("No se pudo")
                        ) {
                            buscando = false

                            if (
                                estado.startsWith(
                                    "No se encontraron"
                                )
                            ) {
                                dispositivos = emptyList()
                            }
                        }
                    }
                )
            },
            enabled = !buscando && !verificando,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = azul
            )
        ) {
            Text(
                if (buscando) {
                    "BUSCANDO ESP32..."
                } else {
                    "BUSCAR ESP32 LOCAL"
                }
            )
        }

        if (buscando || verificando) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = verde
            )
        }

        Text(
            text = mensaje,
            color = azul,
            style = MaterialTheme.typography.bodySmall
        )

        if (dispositivos.isNotEmpty()) {

            Text(
                text = if (buscando) {
                    "Resultados anteriores o en actualizacion"
                } else {
                    "Modulos detectados: ${dispositivos.size}"
                },
                color = azul,
                style = MaterialTheme.typography.bodySmall
            )
        }

        dispositivos.forEach { dispositivo ->

            key(
                dispositivo.nombreServicio,
                dispositivo.ip,
                dispositivo.puerto
            ) {

                val elegido = seleccionado == dispositivo

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Color.White,
                            RoundedCornerShape(10.dp)
                        )
                        .border(
                            1.dp,
                            if (elegido) verde
                            else Color(0xFFDCE3EB),
                            RoundedCornerShape(10.dp)
                        )
                        .clickable(
                            enabled = !buscando && !verificando
                        ) {
                            seleccionado = dispositivo
                            identidad = null
                            mensaje = "Modulo seleccionado."
                        }
                        .padding(12.dp),
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp)
                ) {

                    Text(
                        text = dispositivo.nombreServicio,
                        color = azul,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        text =
                            "${dispositivo.ip}:${dispositivo.puerto}",
                        style = MaterialTheme.typography.bodySmall
                    )

                    Text(
                        text = if (elegido) {
                            "Seleccionado"
                        } else {
                            "Detectado por mDNS"
                        },
                        color = if (elegido) verde else azul,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        Button(
            onClick = {
                seleccionado?.let { verificar(it) }
            },
            enabled = seleccionado != null &&
                !buscando &&
                !verificando &&
                identidad == null,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = verde
            )
        ) {
            Text("CONECTAR MODULO")
        }

        identidad?.let { modulo ->

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Color(0xFFE8F3F1),
                        RoundedCornerShape(10.dp)
                    )
                    .padding(12.dp),
                verticalArrangement =
                    Arrangement.spacedBy(6.dp)
            ) {

                Text(
                    text = "COMUNICACION HTTP VERIFICADA",
                    color = verde,
                    fontWeight = FontWeight.Bold
                )

                Text(modulo.nombre)
                Text(modulo.dispositivoId)
                Text("IP: ${modulo.ip}:${modulo.puerto}")
                Text("Origen: ${modulo.origen}")
                Text("Protocolo: ${modulo.versionProtocolo}")
                Text("Arduino fisico: No")
                Text("Telemetria: Pendiente de integracion")

                OutlinedButton(
                    onClick = {
                        identidad = null
                        seleccionado = null
                        mensaje = "Seleccion local finalizada."
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = rojo
                    )
                ) {
                    Text("DESCONECTAR")
                }
            }
        }

        HorizontalDivider()

        Text(
            text = "Conexion manual alternativa",
            color = azul,
            fontWeight = FontWeight.Medium
        )

        OutlinedTextField(
            value = ipManual,
            onValueChange = { ipManual = it },
            label = { Text("Direccion IP") },
            singleLine = true,
            enabled = !buscando && !verificando,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedButton(
            onClick = {

                verificar(
                    BuscadorEsp32Local.Dispositivo(
                        nombreServicio = "Conexion manual",
                        ip = ipManual.trim(),
                        puerto = 8765
                    )
                )
            },
            enabled = !buscando &&
                !verificando &&
                ipManual.trim() == "10.36.250.228",
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("VERIFICAR IP MANUAL")
        }

        Text(
            text = "IP autorizada en DEBUG: 10.36.250.228",
            style = MaterialTheme.typography.bodySmall
        )
    }
}