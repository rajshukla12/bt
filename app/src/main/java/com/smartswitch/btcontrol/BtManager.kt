package com.smartswitch.btcontrol

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Classic Bluetooth (SPP / RFCOMM) connection.
 * Works with ESP32 (BluetoothSerial), HC-05, HC-06 and any SPP module.
 */
@SuppressLint("MissingPermission") // permissions are checked in MainActivity before any call
object BtManager {

    enum class State { DISCONNECTED, CONNECTING, CONNECTED }

    interface Listener {
        fun onStateChanged(state: State, deviceName: String?, error: String?)
        fun onLineReceived(line: String)
    }

    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()

    @Volatile var state = State.DISCONNECTED; private set
    @Volatile var deviceName: String? = null; private set
    var listener: Listener? = null

    private var socket: BluetoothSocket? = null
    private var out: OutputStream? = null
    private var readThread: Thread? = null
    @Volatile private var userDisconnect = false
    @Volatile private var gen = 0

    @Suppress("DEPRECATION")
    val adapter: BluetoothAdapter? get() = BluetoothAdapter.getDefaultAdapter()

    fun connect(device: BluetoothDevice) {
        if (state == State.CONNECTING) return
        gen++
        val myGen = gen
        disconnectInternal()
        userDisconnect = false
        deviceName = device.name ?: device.address
        setState(State.CONNECTING, null)

        Thread {
            try { adapter?.cancelDiscovery() } catch (_: Exception) {}
            var s: BluetoothSocket? = null
            try {
                s = device.createRfcommSocketToServiceRecord(SPP_UUID)
                s.connect()
            } catch (first: Exception) {
                try { s?.close() } catch (_: Exception) {}
                // Fallback used by many cheap modules / some phones
                try {
                    val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    s = m.invoke(device, 1) as BluetoothSocket
                    s.connect()
                } catch (second: Exception) {
                    try { s?.close() } catch (_: Exception) {}
                    if (myGen == gen) setState(State.DISCONNECTED, "Connection failed: ${first.message ?: "device not reachable"}")
                    return@Thread
                }
            }
            if (myGen != gen) { try { s?.close() } catch (_: Exception) {}; return@Thread }
            socket = s
            out = s!!.outputStream
            setState(State.CONNECTED, null)
            startReading(s.inputStream, myGen)
        }.start()
    }

    private fun startReading(input: InputStream, myGen: Int) {
        readThread = Thread {
            val buf = ByteArray(1024)
            val line = StringBuilder()
            try {
                while (!Thread.currentThread().isInterrupted) {
                    val n = input.read(buf)
                    if (n < 0) break
                    for (i in 0 until n) {
                        val c = buf[i].toInt().toChar()
                        if (c == '\n' || c == '\r') {
                            if (line.isNotEmpty()) {
                                val l = line.toString(); line.setLength(0)
                                main.post { listener?.onLineReceived(l) }
                            }
                        } else line.append(c)
                    }
                    // Modules that send single chars without newline (HC-05 style)
                    if (line.isNotEmpty() && input.available() == 0) {
                        Thread.sleep(40)
                        if (input.available() == 0 && line.isNotEmpty()) {
                            val l = line.toString(); line.setLength(0)
                            main.post { listener?.onLineReceived(l) }
                        }
                    }
                }
            } catch (_: IOException) {
            } catch (_: InterruptedException) {
            }
            if (!userDisconnect && myGen == gen) {
                disconnectInternal()
                setState(State.DISCONNECTED, "Connection lost")
            }
        }.also { it.start() }
    }

    fun send(text: String, onError: ((String) -> Unit)? = null) {
        val o = out
        if (state != State.CONNECTED || o == null) {
            onError?.invoke("Not connected")
            return
        }
        writer.execute {
            try {
                o.write(text.toByteArray())
                o.flush()
            } catch (e: IOException) {
                main.post { onError?.invoke("Send failed") }
                if (!userDisconnect) {
                    disconnectInternal()
                    setState(State.DISCONNECTED, "Connection lost")
                }
            }
        }
    }

    fun disconnect() {
        userDisconnect = true
        gen++
        disconnectInternal()
        setState(State.DISCONNECTED, null)
    }

    private fun disconnectInternal() {
        try { readThread?.interrupt() } catch (_: Exception) {}
        try { out?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        readThread = null; out = null; socket = null
    }

    private fun setState(s: State, error: String?) {
        state = s
        main.post { listener?.onStateChanged(s, deviceName, error) }
    }
}
