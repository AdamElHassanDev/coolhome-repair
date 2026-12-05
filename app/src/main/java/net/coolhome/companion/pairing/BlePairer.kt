package net.coolhome.companion.pairing

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** A Quectel module advertising that it's ready to be set up. */
data class FoundAc(val device: BluetoothDevice, val advert: QuecBleCodec.Advert, val rssi: Int)

/** The module's answer after it joined Wi-Fi: what the cloud needs to bind it. */
data class PairReply(val pk: String, val dk: String, val authCode: String)

/**
 * BLE side of adding an AC, as the official app does it: scan for "QUEC_BLE…" with QUEC manufacturer
 * data, enable notifications on 9c40, wait 1 s, write one 0x7010 frame, read pk/dk/authCode back.
 */
@SuppressLint("MissingPermission")
class BlePairer(private val context: Context) {
  private val manager = context.getSystemService(BluetoothManager::class.java)
  val available: Boolean get() = manager?.adapter != null
  val enabled: Boolean get() = manager?.adapter?.isEnabled == true

  private var scanCallback: ScanCallback? = null

  fun startScan(onFound: (FoundAc) -> Unit, onError: (String) -> Unit) {
    val scanner = manager?.adapter?.bluetoothLeScanner ?: return onError("Bluetooth is off.")
    stopScan()
    val cb = object : ScanCallback() {
      override fun onScanResult(callbackType: Int, result: ScanResult) {
        val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull() ?: return
        if (!name.startsWith(BLUETOOTH_NAME)) return
        val mfr = QuecBleCodec.withCompanyId(result.scanRecord?.getManufacturerSpecificData(COMPANY_ID)) ?: return
        val advert = QuecBleCodec.Advert.parse(mfr) ?: return
        if (advert.configured()) return
        onFound(FoundAc(result.device, advert, result.rssi))
      }

      override fun onScanFailed(errorCode: Int) = onError("Bluetooth scan failed ($errorCode). Turn Bluetooth off and on, then try again.")
    }
    scanCallback = cb
    scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
  }

  fun stopScan() {
    scanCallback?.let { runCatching { manager?.adapter?.bluetoothLeScanner?.stopScan(it) } }
    scanCallback = null
  }

  /**
   * Connects (30 s, 2 retries), sends the Wi-Fi settings, and waits up to 60 s for the module to
   * answer with pk, dk and authCode. [progress] gets short status lines.
   */
  suspend fun provision(target: FoundAc, payload: ByteArray, progress: (String) -> Unit): PairReply {
    var last: Exception? = null
    repeat(3) { attempt ->
      if (attempt > 0) {
        progress("Retrying the Bluetooth connection…")
        delay(2000)
      }
      try {
        return once(target.device, payload, progress)
      } catch (e: ProvisionFailed) {
        throw e
      } catch (e: Exception) {
        last = e
      }
    }
    throw ProvisionFailed(last?.message ?: "Couldn't connect to the AC over Bluetooth.")
  }

  class ProvisionFailed(message: String) : Exception(message)

  private suspend fun once(device: BluetoothDevice, payload: ByteArray, progress: (String) -> Unit): PairReply {
    val connected = CompletableDeferred<Unit>()
    val discovered = CompletableDeferred<Unit>()
    val mtu = CompletableDeferred<Int>()
    val descriptorWritten = CompletableDeferred<Boolean>()
    val writes = Channel<Boolean>(Channel.UNLIMITED)
    val reply = CompletableDeferred<PairReply>()
    val receiver = QuecBleCodec.Receiver()
    val cb = object : BluetoothGattCallback() {
      override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) connected.complete(Unit)
        else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
          val e = IllegalStateException("The AC closed the Bluetooth connection.")
          connected.completeExceptionally(e); discovered.completeExceptionally(e); reply.completeExceptionally(e)
        }
      }
      override fun onMtuChanged(gatt: BluetoothGatt, value: Int, status: Int) { mtu.complete(if (status == BluetoothGatt.GATT_SUCCESS) value else 23) }
      override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) discovered.complete(Unit) else discovered.completeExceptionally(IllegalStateException("Service discovery failed ($status)"))
      }
      override fun onDescriptorWrite(gatt: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { descriptorWritten.complete(status == BluetoothGatt.GATT_SUCCESS) }
      override fun onCharacteristicWrite(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { writes.trySend(status == BluetoothGatt.GATT_SUCCESS) }
      @Deprecated("Pre-33 callback")
      override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic) { feed(c.value) }
      override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { feed(value) }
      private fun feed(bytes: ByteArray?) {
        if (bytes == null) return
        var frame = receiver.offer(bytes)
        while (frame != null) {
          val m = frame.reply()
          val pk = m["pk"]; val dk = m["dk"]; val auth = m["authCode"]
          if (frame.checksumOk && !pk.isNullOrEmpty() && !dk.isNullOrEmpty() && !auth.isNullOrEmpty()) reply.complete(PairReply(pk, dk, auth))
          frame = receiver.offer(ByteArray(0))
        }
      }
    }
    progress("Connecting to the AC over Bluetooth…")
    val gatt = device.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE) ?: throw IllegalStateException("Bluetooth connection unavailable")
    try {
      withTimeout(30_000) { connected.await() }
      gatt.requestMtu(247)
      val size = (withTimeoutOrNull(5_000) { mtu.await() } ?: 23) - 3
      if (!gatt.discoverServices()) throw IllegalStateException("Service discovery failed")
      withTimeout(15_000) { discovered.await() }
      val ch = gatt.services.firstNotNullOfOrNull { s -> s.characteristics.firstOrNull { it.uuid == CHARACTERISTIC } }
        ?: throw ProvisionFailed("This device doesn't offer the Quectel setup service. It may not be a Coolhome AC.")
      gatt.setCharacteristicNotification(ch, true)
      ch.getDescriptor(CCCD)?.let { d ->
        val ok =
          if (Build.VERSION.SDK_INT >= 33) gatt.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
          else @Suppress("DEPRECATION") run { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; gatt.writeDescriptor(d) }
        if (ok) withTimeoutOrNull(5_000) { descriptorWritten.await() }
      }
      delay(1000)
      progress("Sending your Wi-Fi details…")
      val frame = QuecBleCodec.frame(QuecBleCodec.CMD_WIFI_CONFIG, payload, 1000)
      val noResponse = ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0 && ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
      val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
      for (chunk in QuecBleCodec.chunks(frame, size.coerceIn(20, 244))) {
        val started =
          if (Build.VERSION.SDK_INT >= 33) gatt.writeCharacteristic(ch, chunk, type) == BluetoothGatt.GATT_SUCCESS
          else @Suppress("DEPRECATION") run { ch.writeType = type; ch.value = chunk; gatt.writeCharacteristic(ch) }
        if (!started) throw IllegalStateException("Bluetooth write failed")
        if (!(withTimeoutOrNull(5_000) { writes.receive() } ?: noResponse)) throw IllegalStateException("Bluetooth write wasn't accepted")
      }
      progress("Waiting for the AC to join your Wi-Fi…")
      return withTimeoutOrNull(60_000) { reply.await() }
        ?: throw ProvisionFailed("The AC didn't confirm it joined Wi-Fi. Check the network name and password, and that it's a 2.4 GHz network.")
    } finally {
      runCatching { gatt.disconnect() }
      runCatching { gatt.close() }
    }
  }

  companion object {
    const val BLUETOOTH_NAME = "QUEC_BLE"
    /** "QU" little-endian: the manufacturer id Quectel modules advertise under. */
    const val COMPANY_ID = 0x5551
    val CHARACTERISTIC: UUID = UUID.fromString("00009c40-0000-1000-8000-00805f9b34fb")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
  }
}
