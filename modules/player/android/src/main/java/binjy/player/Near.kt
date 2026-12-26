package binjy.player

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.Collections
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * Asks the network at home which media servers are there. Emby, Jellyfin and Plex answer a question sent to everyone; Silo announces itself over mDNS.
 * These are only hints: Binjy checks each one before it's shown. The Windows app does the same in src/near.ts.
 */
fun near(context: Context): List<Map<String, String>> {
  val found = Collections.synchronizedSet(LinkedHashSet<Pair<String, String>>())
  val until = System.currentTimeMillis() + 2500
  fun add(type: String, address: String) { if (Regex("^https?://[^\\s\"]{3,200}$").matches(address)) found.add(type to address) }
  // Answers until the time is up, and asks again now and then, because such messages get lost.
  fun listen(socket: DatagramSocket, ask: () -> Unit, hear: (DatagramPacket) -> Unit) = socket.use {
    it.soTimeout = 400
    val packet = DatagramPacket(ByteArray(9000), 9000)
    ask()
    while (System.currentTimeMillis() < until) try { packet.length = 9000; it.receive(packet); runCatching { hear(packet) } } catch (_: SocketTimeoutException) { ask() }
  }
  val lines = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
  val everyone = lines.flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast } + InetAddress.getByName("255.255.255.255")
  val lock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createMulticastLock("binjy")
  runCatching { lock?.acquire() }

  val jobs = listOf("emby" to "who is EmbyServer?", "jellyfin" to "who is JellyfinServer?").map { (type, words) ->
    thread { runCatching {
      val socket = DatagramSocket().apply { broadcast = true }
      listen(socket, { for (to in everyone) runCatching { socket.send(DatagramPacket(words.toByteArray(), words.length, to, 7359)) } }) {
        // In Docker a server may tell an address that only exists in there, so the one it answered from counts too.
        val says = JSONObject(String(it.data, 0, it.length))
        add(type, says.optString("Address")); add(type, "http://${it.address.hostAddress}:8096")
      }
    } }
  } + thread { runCatching {
    val socket = DatagramSocket().apply { broadcast = true }
    val words = "M-SEARCH * HTTP/1.0\r\n\r\n".toByteArray()
    listen(socket, { for (to in everyone + InetAddress.getByName("239.0.0.250")) runCatching { socket.send(DatagramPacket(words, words.size, to, 32414)) } }) {
      val says = String(it.data, 0, it.length)
      if ("plex/media-server" in says) add("plex", "http://${it.address.hostAddress}:${Regex("(?im)^Port: *(\\d+)").find(says)?.groupValues?.get(1) ?: 32400}")
    }
  } } + thread { runCatching {
    // Silo only answers questions from the mDNS port, to everyone. It tells the port of its own API; Binjy uses the one for Jellyfin apps.
    val group = InetAddress.getByName("224.0.0.251")
    val name = byteArrayOf(5) + "_silo".toByteArray()
    val question = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0) + name + byteArrayOf(4) + "_tcp".toByteArray() + byteArrayOf(5) + "local".toByteArray() + byteArrayOf(0, 0, 12, 0, 1)
    val socket = MulticastSocket(null as SocketAddress?).apply { reuseAddress = true; bind(InetSocketAddress(5353)) }
    val ways = lines.filter { it.supportsMulticast() }
    for (way in ways) runCatching { socket.joinGroup(InetSocketAddress(group, 5353), way) }
    listen(socket, { for (way in ways) runCatching { socket.networkInterface = way; socket.send(DatagramPacket(question, question.size, group, 5353)) } }) {
      if (it.length > 12 && it.data[2] < 0 && String(it.data, 0, it.length, Charsets.ISO_8859_1).contains(String(name, Charsets.ISO_8859_1))) add("silo", "http://${it.address.hostAddress}:8096")
    }
  } }
  jobs.forEach { it.join() }
  runCatching { lock?.release() }
  return found.sortedBy { it.first == "silo" }.take(24).map { mapOf("type" to it.first, "address" to it.second) }   // a Jellyfin next to it on the same computer is no Silo
}
