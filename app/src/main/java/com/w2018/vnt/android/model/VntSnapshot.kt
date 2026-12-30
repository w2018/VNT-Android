package com.w2018.vnt.android.model

import org.json.JSONArray
import org.json.JSONObject

data class PeerItem(
    val ip: String = "",
    val name: String = "",
    val version: String = "",
    val clientType: String = "VNT",
    val online: Boolean = false,
    val direct: Boolean = false,
    val routeProtocol: String? = null,
    val routeMetric: Int? = null,
    val rtt: Int? = null,
    val keyEqual: Int = 0,
    val lossSent: Long = 0,
    val lossReceived: Long = 0,
    val lossRate: Double = 0.0,
    val txBytes: Long = 0,
    val rxBytes: Long = 0,
    val hasTraffic: Boolean = false,
    val advertisedSubnets: List<String> = emptyList(),
    val isSelf: Boolean = false
)

data class ServerItem(
    val serverId: Int = 0,
    val serverAddr: String = "",
    val connected: Boolean = false,
    val rtt: Int? = null,
    val dataVersion: Long = 0,
    val serverVersion: String? = null
)

data class RouteDetailItem(
    val routeKey: String = "",
    val protocol: String = "",
    val metric: Int = 0,
    val rtt: Int = 0
)

data class RouteItem(
    val ip: String = "",
    val routes: List<RouteDetailItem> = emptyList()
)

data class LogItem(
    val level: String = "info",
    val time: String = "",
    val message: String = ""
)

/** :vpn 进程推送的状态快照（跨进程 JSON 传输） */
data class VntSnapshot(
    val status: String = STATUS_IDLE,
    val error: String? = null,
    val profileName: String = "",
    val startedAt: Long = 0L,
    val ip: String = "",
    val prefixLen: Int = 24,
    val gateway: String = "",
    val mtu: Int = 1380,
    val virtualIpv6: String = "",
    val natType: String? = null,
    val publicIps: List<String> = emptyList(),
    val natIpv6: String? = null,
    val listenAddresses: List<String> = emptyList(),
    val servers: List<ServerItem> = emptyList(),
    val peers: List<PeerItem> = emptyList(),
    val routes: List<RouteItem> = emptyList(),
    val logs: List<LogItem> = emptyList()
) {
    val isRunning: Boolean get() = status == STATUS_RUNNING
    val onlinePeers: List<PeerItem> get() = peers.filter { it.online }
    val remoteOnlinePeers: List<PeerItem> get() = onlinePeers.filter { !it.isSelf }
    val directCount: Int get() = remoteOnlinePeers.count { it.direct }
    val relayCount: Int get() = remoteOnlinePeers.count { !it.direct }
    val connectedServers: Int get() = servers.count { it.connected }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("status", status)
        o.put("error", error ?: JSONObject.NULL)
        o.put("profileName", profileName)
        o.put("startedAt", startedAt)
        o.put("ip", ip)
        o.put("prefixLen", prefixLen)
        o.put("gateway", gateway)
        o.put("mtu", mtu)
        o.put("virtualIpv6", virtualIpv6)
        o.put("natType", natType ?: JSONObject.NULL)
        o.put("publicIps", JSONArray(publicIps))
        o.put("natIpv6", natIpv6 ?: JSONObject.NULL)
        o.put("listenAddresses", JSONArray(listenAddresses))
        o.put("servers", JSONArray().also { arr ->
            servers.forEach { s ->
                arr.put(JSONObject().apply {
                    put("serverId", s.serverId)
                    put("serverAddr", s.serverAddr)
                    put("connected", s.connected)
                    put("rtt", s.rtt ?: JSONObject.NULL)
                    put("dataVersion", s.dataVersion)
                    put("serverVersion", s.serverVersion ?: JSONObject.NULL)
                })
            }
        })
        o.put("peers", JSONArray().also { arr ->
            peers.forEach { p ->
                arr.put(JSONObject().apply {
                    put("ip", p.ip)
                    put("name", p.name)
                    put("version", p.version)
                    put("clientType", p.clientType)
                    put("online", p.online)
                    put("direct", p.direct)
                    put("routeProtocol", p.routeProtocol ?: JSONObject.NULL)
                    put("routeMetric", p.routeMetric ?: JSONObject.NULL)
                    put("rtt", p.rtt ?: JSONObject.NULL)
                    put("keyEqual", p.keyEqual)
                    put("lossSent", p.lossSent)
                    put("lossReceived", p.lossReceived)
                    put("lossRate", p.lossRate)
                    put("txBytes", p.txBytes)
                    put("rxBytes", p.rxBytes)
                    put("hasTraffic", p.hasTraffic)
                    put("advertisedSubnets", JSONArray(p.advertisedSubnets))
                    put("isSelf", p.isSelf)
                })
            }
        })
        o.put("routes", JSONArray().also { arr ->
            routes.forEach { r ->
                arr.put(JSONObject().apply {
                    put("ip", r.ip)
                    put("routes", JSONArray().also { ra ->
                        r.routes.forEach { d ->
                            ra.put(JSONObject().apply {
                                put("routeKey", d.routeKey)
                                put("protocol", d.protocol)
                                put("metric", d.metric)
                                put("rtt", d.rtt)
                            })
                        }
                    })
                })
            }
        })
        o.put("logs", JSONArray().also { arr ->
            logs.forEach { l ->
                arr.put(JSONObject().apply {
                    put("level", l.level)
                    put("time", l.time)
                    put("message", l.message)
                })
            }
        })
        return o
    }

    companion object {
        const val STATUS_IDLE = "idle"
        const val STATUS_STARTING = "starting"
        const val STATUS_RUNNING = "running"
        const val STATUS_STOPPING = "stopping"
        const val STATUS_ERROR = "error"

        fun fromJson(json: String): VntSnapshot {
            return try {
                parse(JSONObject(json))
            } catch (e: Exception) {
                VntSnapshot()
            }
        }

        private fun parse(o: JSONObject): VntSnapshot {
            val servers = ArrayList<ServerItem>()
            o.optJSONArray("servers")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    servers.add(ServerItem(
                        serverId = s.optInt("serverId"),
                        serverAddr = s.optString("serverAddr"),
                        connected = s.optBoolean("connected"),
                        rtt = if (s.isNull("rtt")) null else s.optInt("rtt"),
                        dataVersion = s.optLong("dataVersion"),
                        serverVersion = if (s.isNull("serverVersion")) null else s.optString("serverVersion")
                    ))
                }
            }
            val peers = ArrayList<PeerItem>()
            o.optJSONArray("peers")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    val subnets = ArrayList<String>()
                    p.optJSONArray("advertisedSubnets")?.let { sa ->
                        for (j in 0 until sa.length()) subnets.add(sa.optString(j))
                    }
                    peers.add(PeerItem(
                        ip = p.optString("ip"),
                        name = p.optString("name"),
                        version = p.optString("version"),
                        clientType = p.optString("clientType", "VNT"),
                        online = p.optBoolean("online"),
                        direct = p.optBoolean("direct"),
                        routeProtocol = if (p.isNull("routeProtocol")) null else p.optString("routeProtocol"),
                        routeMetric = if (p.isNull("routeMetric")) null else p.optInt("routeMetric"),
                        rtt = if (p.isNull("rtt")) null else p.optInt("rtt"),
                        keyEqual = p.optInt("keyEqual"),
                        lossSent = p.optLong("lossSent"),
                        lossReceived = p.optLong("lossReceived"),
                        lossRate = p.optDouble("lossRate", 0.0),
                        txBytes = p.optLong("txBytes"),
                        rxBytes = p.optLong("rxBytes"),
                        hasTraffic = p.optBoolean("hasTraffic"),
                        advertisedSubnets = subnets,
                        isSelf = p.optBoolean("isSelf")
                    ))
                }
            }
            val routes = ArrayList<RouteItem>()
            o.optJSONArray("routes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val r = arr.optJSONObject(i) ?: continue
                    val details = ArrayList<RouteDetailItem>()
                    r.optJSONArray("routes")?.let { ra ->
                        for (j in 0 until ra.length()) {
                            val d = ra.optJSONObject(j) ?: continue
                            details.add(RouteDetailItem(
                                routeKey = d.optString("routeKey"),
                                protocol = d.optString("protocol"),
                                metric = d.optInt("metric"),
                                rtt = d.optInt("rtt")
                            ))
                        }
                    }
                    routes.add(RouteItem(ip = r.optString("ip"), routes = details))
                }
            }
            val logs = ArrayList<LogItem>()
            o.optJSONArray("logs")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val l = arr.optJSONObject(i) ?: continue
                    logs.add(LogItem(
                        level = l.optString("level", "info"),
                        time = l.optString("time"),
                        message = l.optString("message")
                    ))
                }
            }
            val publicIps = ArrayList<String>()
            o.optJSONArray("publicIps")?.let { arr ->
                for (i in 0 until arr.length()) publicIps.add(arr.optString(i))
            }
            val listen = ArrayList<String>()
            o.optJSONArray("listenAddresses")?.let { arr ->
                for (i in 0 until arr.length()) listen.add(arr.optString(i))
            }
            return VntSnapshot(
                status = o.optString("status", STATUS_IDLE),
                error = if (o.isNull("error")) null else o.optString("error"),
                profileName = o.optString("profileName"),
                startedAt = o.optLong("startedAt"),
                ip = o.optString("ip"),
                prefixLen = o.optInt("prefixLen", 24),
                gateway = o.optString("gateway"),
                mtu = o.optInt("mtu", 1380),
                virtualIpv6 = o.optString("virtualIpv6"),
                natType = if (o.isNull("natType")) null else o.optString("natType"),
                publicIps = publicIps,
                natIpv6 = if (o.isNull("natIpv6")) null else o.optString("natIpv6"),
                listenAddresses = listen,
                servers = servers,
                peers = peers,
                routes = routes,
                logs = logs
            )
        }
    }
}