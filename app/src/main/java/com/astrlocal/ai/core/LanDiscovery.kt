package com.astrlocal.ai.core

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

data class LanPeer(
    val name: String,       // 对端显示名，例如 "AstrLocal · 192.168.1.5"
    val host: String,       // "192.168.1.5"
    val port: Int,          // 8100
    val info: String = ""   // 可选补充信息（例如模型名），可为空
) {
    val baseUrl: String get() = "http://$host:$port"
}

/**
 * 局域网发现：mDNS/DNS-SD 广播 + 浏览，外加 /24 网段扫描兜底。
 *
 * 约定：
 * - 所有方法都可以从后台协程直接调用；内部自己切 IO 调度器，不做主线程阻塞 IO。
 * - 任何失败（没权限 / 系统 NsdManager 抽风 / 网络不通）都只记日志并返回空结果，不向调用方抛异常。
 * - NsdManager 同一时刻只允许一个 resolve，这里用 [Mutex] 串行化；多个 browse 并发也不会互相踩。
 */
class LanDiscovery(private val context: Context) {

    private val nsdManager: NsdManager? by lazy {
        runCatching { context.getSystemService(Context.NSD_SERVICE) as? NsdManager }.getOrNull()
    }

    // ------------------------------------------------------------------ 广播

    /** 当前已注册的 listener，stopAdvertise 用它反注册（必须和注册时是同一个对象）。 */
    @Volatile
    private var registrationListener: NsdManager.RegistrationListener? = null

    /** 注册还没回调完成就被要求停掉时，把 listener 记在这里，等 onServiceRegistered 再补一次反注册。 */
    @Volatile
    private var pendingUnregister: NsdManager.RegistrationListener? = null

    /**
     * 把本机的 HTTP 服务广播到局域网（mDNS/DNS-SD）。
     * 端口变化时先 [stopAdvertise] 再重新调用；这里内部会先停掉旧的，避免同一条记录挂两个端口。
     */
    fun advertise(port: Int, name: String) {
        val nsd = nsdManager ?: run {
            Log.w(TAG, "NsdManager 不可用，跳过 mDNS 广播")
            return
        }

        // 端口或名字变了就先把旧的撤掉，否则局域网里会残留一条指向旧端口的记录
        stopAdvertise()

        val info = NsdServiceInfo().apply {
            serviceName = name.ifBlank { DEFAULT_SERVICE_NAME }  // 空名字会让系统抛 IllegalArgumentException
            serviceType = SERVICE_TYPE                            // 注意：注册用的类型不带结尾的点
            this.port = port
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                if (pendingUnregister === this) {
                    // 注册期间就被要求停止：现在才轮到安全反注册
                    pendingUnregister = null
                    runCatching { nsd.unregisterService(this) }
                    return
                }
                Log.i(TAG, "mDNS 广播已注册: ${serviceInfo.serviceName} 端口 ${serviceInfo.port}")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                if (pendingUnregister === this) pendingUnregister = null
                Log.w(TAG, "mDNS 广播注册失败: errorCode=$errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "mDNS 广播已注销")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "mDNS 广播注销失败: errorCode=$errorCode")
            }
        }

        val result = runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
        if (result.isSuccess) {
            registrationListener = listener
        } else {
            Log.w(TAG, "mDNS 广播失败: ${result.exceptionOrNull()?.message}")
        }
    }

    /** 撤销 [advertise]。重复调用是安全的（内部吞掉 Android 抛的 IllegalArgumentException）。 */
    fun stopAdvertise() {
        val nsd = nsdManager ?: return
        val listener = registrationListener ?: return
        registrationListener = null
        val result = runCatching { nsd.unregisterService(listener) }
        if (result.isFailure) {
            // 注册/注销还在异步途中时 Android 会抛 IllegalArgumentException；
            // 记下 listener，等 onServiceRegistered 回调到来时再补一次反注册。
            pendingUnregister = listener
            Log.d(TAG, "mDNS 广播注销延后: ${result.exceptionOrNull()?.message}")
        }
    }

    // ------------------------------------------------------------------ mDNS 浏览

    /**
     * 通过 mDNS 搜索局域网内其它 AstrLocal 实例。
     * 找到的服务按 host:port 去重；等待 [timeoutMs] 后停止搜索并返回，失败返回空列表。
     */
    suspend fun browse(timeoutMs: Long = 6000): List<LanPeer> = withContext(Dispatchers.IO) {
        val nsd = nsdManager ?: return@withContext emptyList()
        if (timeoutMs <= 0L) return@withContext emptyList()

        // 发现回调在 NsdManager 自己的线程上；用 Channel 把「发现」和「逐个 resolve」解耦，
        // 保证 resolve 永远是串行的。
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val peers = LinkedHashMap<String, LanPeer>()   // 只由下面的 consumer 协程写，读之前会 join，无需加锁

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                Log.i(TAG, "mDNS 搜索已开始: $serviceType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                // 个别机型会回调到别的服务类型，按类型再过滤一遍（回调里的类型带结尾的点）
                if (serviceInfo.serviceType.trimEnd('.') != SERVICE_TYPE) return
                found.trySend(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit   // 已发现的保留，不删

            override fun onDiscoveryStopped(serviceType: String) {
                found.close()
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS 搜索启动失败: errorCode=$errorCode")
                found.close()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS 停止搜索失败: errorCode=$errorCode")
                found.close()
            }
        }

        val started = runCatching {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.isSuccess
        if (!started) {
            found.close()
            return@withContext emptyList()
        }

        // 串行消费：一次只 resolve 一个，resolve 完稍等一下再取下一个
        val consumer = launch {
            val seenNames = HashSet<String>()
            for (info in found) {
                if (!seenNames.add(info.serviceName.orEmpty())) continue   // 同一个实例可能被重复上报
                val peer = runCatching { resolveOne(nsd, info) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                if (peer != null) {
                    val key = "${peer.host}:${peer.port}"
                    if (key !in peers) peers[key] = peer
                }
                delay(RESOLVE_GAP_MS.milliseconds)   // 给底层一点收尾时间，避免下一次 resolve 撞 "already in progress"
            }
        }

        try {
            delay(timeoutMs.milliseconds)   // 搜索窗口：这段时间内发现的服务都会陆续被 resolve
        } finally {
            // 无论正常结束还是被取消，都必须把 discovery 关掉，否则会一直占着 mDNS
            withContext(NonCancellable) {
                runCatching { nsd.stopServiceDiscovery(listener) }
                found.close()
                // 等 consumer 收尾（它自己很快会结束队列循环）；卡在 resolve 上就直接取消，再等它真正退出，
                // 避免在它写 map 的同时去读
                if (withTimeoutOrNull(1000.milliseconds) { consumer.join() } == null) {
                    consumer.cancel()
                    consumer.join()
                }
            }
        }

        peers.values.toList()
    }

    /**
     * resolve 单个服务。NsdManager 同一时刻只允许一个 resolve，所以整段用 [resolveLock] 串行化。
     * 失败（包括回调不来导致的超时）返回 null，由调用方跳过。
     */
    @Suppress("DEPRECATION")   // NsdServiceInfo.host / resolveService 在新系统上被标记废弃，但仍可用且行为一致
    private suspend fun resolveOne(nsd: NsdManager, info: NsdServiceInfo): LanPeer? =
        resolveLock.withLock {
            withTimeoutOrNull(RESOLVE_TIMEOUT_MS.milliseconds) {
                suspendCancellableCoroutine { cont ->
                    val listener = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            // 单个解析失败（对端刚下线等）按「没找到」处理，不影响其它条目
                            if (cont.isActive) cont.resumeWith(Result.success(null))
                        }

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            if (!cont.isActive) return
                            val host = runCatching { serviceInfo.host?.hostAddress }
                                .getOrNull().orEmpty()
                            val resolvedPort = serviceInfo.port
                            val peer = if (
                                // 部分机型拿不到 host；IPv6 字面量又没法直接拼进 http://host:port，都跳过
                                host.isBlank() || host.contains(':') || resolvedPort <= 0
                            ) {
                                null
                            } else {
                                LanPeer(
                                    name = serviceInfo.serviceName?.takeIf { it.isNotBlank() }
                                        ?: "AstrLocal · $host",
                                    host = host,
                                    port = resolvedPort
                                )
                            }
                            cont.resumeWith(Result.success(peer))
                        }
                    }
                    runCatching { nsd.resolveService(info, listener) }
                        .onFailure {
                            Log.w(TAG, "resolve 启动失败: ${it.message}")
                            if (cont.isActive) cont.resumeWith(Result.success(null))
                        }
                }
            }
        }

    // ------------------------------------------------------------------ 网段扫描兜底

    /**
     * 扫描本机所在 /24 网段：并发请求 `GET http://ip:port/health`，按返回 JSON 的 name 字段识别。
     * 本机地址会跳过；整体超时取 `timeoutMs + 1500`，超时则返回已拿到的部分结果。
     */
    suspend fun scanSubnet(port: Int = 8100, timeoutMs: Long = 4000): List<LanPeer> =
        withContext(Dispatchers.IO) {
            val local = localIpv4()
            if (local == null) {
                Log.w(TAG, "找不到本机 IPv4，跳过网段扫描")
                return@withContext emptyList()
            }
            val prefix = local.substringBeforeLast('.', "")
            if (prefix.isEmpty()) return@withContext emptyList()

            val client = probeClient
            val permits = Semaphore(SCAN_CONCURRENCY)
            val peers = ConcurrentLinkedQueue<LanPeer>()

            val finishedInTime = withTimeoutOrNull((timeoutMs + SCAN_SLACK_MS).milliseconds) {
                coroutineScope {
                    (1..254).map { last ->
                        async {
                            val host = "$prefix.$last"
                            if (host == local) return@async   // 自己不用探
                            permits.withPermit {
                                val peer = runCatching { probe(client, host, port) }
                                    .onFailure { if (it is CancellationException) throw it }
                                    .getOrNull()
                                if (peer != null) peers.add(peer)
                            }
                        }
                    }.awaitAll()
                    true
                }
            }

            if (finishedInTime == null) Log.w(TAG, "网段扫描超时，返回已发现的部分结果")

            peers.toList().sortedBy { it.host.substringAfterLast('.').toIntOrNull() ?: Int.MAX_VALUE }
        }

    /** 探一个 IP：2xx 且能解析出 JSON 才算命中。任何异常都算「不是对端」。 */
    private fun probe(client: OkHttpClient, host: String, port: Int): LanPeer? {
        val req = Request.Builder()
            .url("http://$host:$port/health")
            .header("Accept", "application/json")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body.string()
            if (body.isBlank()) return null
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return null

            val name = json.optString("name").takeIf { it.isNotBlank() }
                ?: "AstrLocal · $host"   // 对端没给 name 就按约定拼一个
            val model = json.optString("model").takeIf { it.isNotBlank() }.orEmpty()
            return LanPeer(name = name, host = host, port = port, info = model)
        }
    }

    /** 本机 IPv4：跳过 loopback / 链路本地 / VPN（tun、ppp）接口上的地址。 */
    private fun localIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .asSequence()
            .filter { it.isUp && !it.isLoopback }
            .filter { iface ->
                val n = iface.name.lowercase()
                !n.startsWith("tun") && !n.startsWith("ppp")
            }
            .flatMap { it.inetAddresses.toList().asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { addr ->
                !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.hostAddress.isNullOrBlank()
            }
            ?.hostAddress
    }.getOrNull()

    // ------------------------------------------------------------------ 内部状态

    /** 保护 NsdManager.resolveService：系统只允许一个 resolve 在飞。 */
    private val resolveLock = Mutex()

    /** 探针用的客户端只建一次：够短的超时，扫不活的 IP 不至于拖住整轮。 */
    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(PROBE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PROBE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(PROBE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)   // 死主机没必要重试一遍
            .build()
    }
}

// 文件级私有常量：不占用类的公开 API（companion 里的 const 会变成 public static 字段）
private const val TAG = "LanDiscovery"

/** 服务类型：注册/发现用的形式不带结尾的点，回调里带的带。 */
private const val SERVICE_TYPE = "_astrlocal._tcp"
private const val DEFAULT_SERVICE_NAME = "AstrLocal"

private const val RESOLVE_TIMEOUT_MS = 3000L
private const val RESOLVE_GAP_MS = 50L

private const val PROBE_CONNECT_TIMEOUT_MS = 700L
private const val PROBE_READ_TIMEOUT_MS = 900L
private const val PROBE_CALL_TIMEOUT_MS = 1500L

private const val SCAN_CONCURRENCY = 48
private const val SCAN_SLACK_MS = 1500L
