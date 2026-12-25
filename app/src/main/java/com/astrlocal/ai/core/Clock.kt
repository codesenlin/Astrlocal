package com.astrlocal.ai.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Duration.Companion.milliseconds

/**
 * 网络授时。
 *
 * 模型本身没有时钟，它只会照着提示词里写的日期说话 —— 手机上那个时间要么是「设备时钟」，
 * 要么是我们从网络拿到的真时间。这里先问阿里云 NTP（UDP 123，SNTP 报文），
 * 拿不到就退到 HTTP 的 Date 响应头，两条都不行才用设备时钟。
 */
data class ClockState(
    val synced: Boolean = false,
    val source: String = "设备时钟",
    val offsetMs: Long = 0L,
    val checkedAt: Long = 0L,
    val message: String = "尚未校时"
)

object Clock {

    private val hosts = listOf(
        "ntp.aliyun.com",
        "ntp1.aliyun.com",
        "ntp2.aliyun.com",
        "cn.pool.ntp.org",
        "time.windows.com"
    )

    private const val NTP_PORT = 123
    /** 1900-01-01 到 1970-01-01 的秒数，SNTP 时间戳以 1900 为纪元。 */
    private const val NTP_EPOCH_DELTA = 2_208_988_800L

    private val zone: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    private val _state = MutableStateFlow(ClockState())
    val state: StateFlow<ClockState> = _state.asStateFlow()

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /** 带偏移的当前时间（毫秒）。 */
    fun now(): Long = System.currentTimeMillis() + _state.value.offsetMs

    fun nowDate(): Date = Date(now())

    /** `2026-12-06 13:50:21` */
    fun stamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply { timeZone = zone }.format(nowDate())

    /** `2026年12月6日 星期六 13:50` */
    fun human(): String {
        val cal = Calendar.getInstance(zone).apply { time = nowDate() }
        val date = SimpleDateFormat("yyyy年M月d日", Locale.CHINA).apply { timeZone = zone }.format(cal.time)
        val week = arrayOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六")[cal.get(Calendar.DAY_OF_WEEK) - 1]
        val hm = SimpleDateFormat("HH:mm", Locale.CHINA).apply { timeZone = zone }.format(cal.time)
        return "$date $week $hm"
    }

    /** 给提示词用的一行：`2026-12-06 13:50（星期六，北京时间，已网络校时）` */
    fun promptLine(): String {
        val s = _state.value
        val tag = if (s.synced) "已网络校时" else "设备时钟，未校时"
        return stamp() + "（" + weekday() + "，" + "北京时间，$tag）"
    }

    fun weekday(): String {
        val cal = Calendar.getInstance(zone).apply { time = nowDate() }
        return arrayOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六")[cal.get(Calendar.DAY_OF_WEEK) - 1]
    }

    /**
     * 校时：NTP 优先，失败退 HTTP Date 头。`force=false` 时 10 分钟内不重复请求。
     */
    suspend fun sync(force: Boolean = false): ClockState = withContext(Dispatchers.IO) {
        val cur = _state.value
        if (!force && cur.synced && System.currentTimeMillis() - cur.checkedAt < 10 * 60_000L) return@withContext cur

        for (host in hosts) {
            val offset = withTimeoutOrNull(2500L.milliseconds) { ntpOffset(host) }
            if (offset != null) {
                val st = ClockState(
                    synced = true,
                    source = "NTP · $host",
                    offsetMs = offset,
                    checkedAt = System.currentTimeMillis(),
                    message = "已校时（偏差 ${if (offset >= 0) "+" else ""}${offset}ms）"
                )
                _state.value = st
                return@withContext st
            }
        }

        val httpTime = withTimeoutOrNull(6000L.milliseconds) { httpOffset() }
        if (httpTime != null) {
            val st = ClockState(
                synced = true,
                source = "HTTP Date",
                offsetMs = httpTime,
                checkedAt = System.currentTimeMillis(),
                message = "NTP 不通，已用网页时间校准（偏差 ${if (httpTime >= 0) "+" else ""}${httpTime}ms）"
            )
            _state.value = st
            return@withContext st
        }

        val st = ClockState(
            synced = false,
            source = "设备时钟",
            offsetMs = 0L,
            checkedAt = System.currentTimeMillis(),
            message = "NTP 与网页时间都没连上，暂用设备时钟"
        )
        _state.value = st
        st
    }

    // ------------------------------------------------------------------ NTP

    /** 一次 SNTP 往返，返回「服务器时间 - 本机时间」的偏移（毫秒）。 */
    private fun ntpOffset(host: String): Long? {
        var socket: DatagramSocket? = null
        return try {
            val address = InetAddress.getByName(host)
            socket = DatagramSocket().apply { soTimeout = 2000 }
            val request = ByteArray(48)
            request[0] = 0x1B // LI=0, VN=3, Mode=3(客户端)

            val t1 = System.currentTimeMillis()
            val transmit = toNtpSeconds(t1 + NTP_EPOCH_DELTA * 1000L)
            // 把发送时间写进 Transmit Timestamp（字节 40..47），服务器会原样回显到 Originate
            System.arraycopy(transmit, 0, request, 40, 8)

            val packet = DatagramPacket(request, request.size, address, NTP_PORT)
            socket.send(packet)

            val buffer = ByteArray(48)
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)
            val t4 = System.currentTimeMillis()

            val t2 = fromNtpSeconds(buffer, 32) // Receive Timestamp
            val t3 = fromNtpSeconds(buffer, 40) // Transmit Timestamp
            // 标准 NTP 偏移公式：((T2 - T1) + (T3 - T4)) / 2
            ((t2 - t1) + (t3 - t4)) / 2
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun toNtpSeconds(ms: Long): ByteArray {
        val seconds = ms / 1000L
        val fraction = ((ms % 1000L) * 0x100000000L) / 1000L
        return ByteArray(8).apply {
            putInt(0, seconds.toInt())
            putInt(4, fraction.toInt())
        }
    }

    private fun fromNtpSeconds(buf: ByteArray, at: Int): Long {
        val seconds = readInt(buf, at).toLong() and 0xFFFFFFFFL
        val fraction = readInt(buf, at + 4).toLong() and 0xFFFFFFFFL
        return (seconds - NTP_EPOCH_DELTA) * 1000L + (fraction * 1000L / 0x100000000L)
    }

    private fun ByteArray.putInt(index: Int, value: Int) {
        this[index] = ((value ushr 24) and 0xFF).toByte()
        this[index + 1] = ((value ushr 16) and 0xFF).toByte()
        this[index + 2] = ((value ushr 8) and 0xFF).toByte()
        this[index + 3] = (value and 0xFF).toByte()
    }

    private fun readInt(buf: ByteArray, index: Int): Int =
        ((buf[index].toInt() and 0xFF) shl 24) or
            ((buf[index + 1].toInt() and 0xFF) shl 16) or
            ((buf[index + 2].toInt() and 0xFF) shl 8) or
            (buf[index + 3].toInt() and 0xFF)

    // ------------------------------------------------------------------ HTTP 兜底

    /** 用响应头里的 Date 反推偏移；服务器精度到秒，够用了。 */
    private fun httpOffset(): Long? = runCatching {
        val urls = listOf("https://www.bing.com/", "https://www.baidu.com/", "https://www.cloudflare.com/")
        for (url in urls) {
            val req = Request.Builder().url(url).head().build()
            http.newCall(req).execute().use { resp ->
                val header = resp.header("Date") ?: return@use null
                val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }
                val server = format.parse(header)?.time ?: return@use null
                return server - System.currentTimeMillis()
            }
        }
        null
    }.getOrNull()
}
