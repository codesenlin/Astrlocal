package com.astrlocal.ai.core.plugin

import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** 一次插件执行的结果：正文 + 要挂在气泡下面的按钮。 */
data class PluginResult(
    val text: String,
    val buttons: List<String> = emptyList(),
    val ok: Boolean = true
)

/**
 * 插件执行器。
 *
 * 四种来源各有各的取数方式，共同点是「先拿到真实数据，再让模型按插件里写的风格复述」——
 * 模型挂了也不会露馅，会退化成直接展示取到的原始数据。
 */
class PluginRunner(private val container: AppContainer) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun run(plugin: CustomPlugin, args: String): PluginResult = withContext(Dispatchers.IO) {
        runCatching {
            when (plugin.source) {
                CustomPlugin.SOURCE_WEATHER -> weather(plugin, args)
                CustomPlugin.SOURCE_SEARCH -> search(plugin, args)
                CustomPlugin.SOURCE_HTTP -> httpSource(plugin, args)
                else -> modelOnly(plugin, args)
            }
        }.getOrElse { t ->
            PluginResult(
                "插件「${plugin.name}」执行失败：${t.message ?: t::class.simpleName}",
                plugin.buttons,
                ok = false
            )
        }
    }

    /* --------------------------------------------------------------- 天气 */

    /**
     * 天气的来源顺序，和用户要求一致：UAPI 聚合接口 → 官方（中国气象局）→ 两源对比总结。
     * 两个都挂了才退回 Open-Meteo + 地名解析那套老逻辑，保证「至少有个数」。
     */
    private suspend fun weather(plugin: CustomPlugin, args: String): PluginResult {
        if (args.isBlank()) {
            return PluginResult(plugin.usage.ifBlank { "请输入 ${plugin.trigger} 城市" }, listOf("刷新"), ok = false)
        }

        val parts = args.split(Regex("[\\s,，]+")).filter { it.isNotBlank() }
        val city = parts.getOrNull(0).orEmpty()
        val district = parts.getOrNull(1).orEmpty()
        val query = if (district.isBlank()) city else city + district

        val uapi = runCatching { uapiWeather(query) }.getOrNull()
            ?: runCatching { uapiWeather(city) }.getOrNull()
        val official = runCatching { nmcWeather(city, district, uapi?.province.orEmpty()) }.getOrNull()

        if (uapi != null && official != null) {
            val factual = compareFacts(uapi, official)
            val summary = compareSummary(args, factual)
            return PluginResult(summary ?: factual, plugin.buttons)
        }
        uapi?.let { return PluginResult(uapi.render(), plugin.buttons) }
        official?.let { return PluginResult(official.render(), plugin.buttons) }

        // 两个公开接口都不通，退回 Open-Meteo
        val place = locate(district, city)
            ?: return PluginResult(
                "两个天气源都没查通，也没定位到「$args」。换个写法试试，比如「/天气 舟山」「/天气 舟山市 嵊泗县」。",
                plugin.buttons,
                ok = false
            )
        val data = forecast(place)
            ?: return PluginResult("已定位到 ${place.label}，但天气接口都没有返回数据，稍后再试。", plugin.buttons, ok = false)

        val factual = buildString {
            appendLine("地点：${place.label}（${"%.2f".format(place.lat)}, ${"%.2f".format(place.lon)}）")
            appendLine("现在：${data.nowText}")
            appendLine("今天：${data.todayText}")
            data.days.drop(1).forEach { appendLine("${it.date}：${it.text}，${it.min}~${it.max}℃") }
            append("数据：Open-Meteo（${data.updatedAt}，UAPI 与中央气象台都没连上）")
        }
        return PluginResult(style(plugin, args, factual) ?: factual, plugin.buttons)
    }

    /* UAPI ------------------------------------------------------------------ */

    /** 一个天气源的结果，字段统一成「现在 / 今天 / 未来几天 / 备注」。 */
    private data class WeatherSrc(
        val name: String,
        val place: String,
        val province: String,
        val now: String,
        val today: String,
        val days: List<String>,
        val note: String = ""
    ) {
        fun render(): String = buildString {
            appendLine("【$name】$place")
            appendLine("现在：$now")
            appendLine("今天：$today")
            days.forEach { appendLine(it) }
            if (note.isNotBlank()) append(note)
        }.trim()
    }

    private fun uapiWeather(q: String): WeatherSrc? = runCatching {
        val url = "https://uapis.cn/api/v1/misc/weather?city=" + URLEncoder.encode(q, "UTF-8") +
            "&forecast=true&extended=true"
        val o = JSONObject(get(url) ?: return null)
        val weather = o.optString("weather", "")
        if (weather.isBlank()) return null

        val province = o.optString("province", "")
        val cityName = o.optString("city", "")
        val district = o.optString("district", "")
        val place = listOf(province, cityName, district).filter { it.isNotBlank() }.distinct().joinToString(" ")

        val temp = o.optDouble("temperature", Double.NaN)
        val feels = o.optDouble("feels_like", Double.NaN)
        val hum = o.optDouble("humidity", Double.NaN)
        val aqi = o.optInt("aqi", -1)
        val aqiCat = o.optString("aqi_category", "")
        val wind = o.optString("wind_direction", "") + o.optString("wind_power", "")

        val now = buildString {
            append(weather)
            if (!temp.isNaN()) append(" ${trimNum(temp)}℃")
            if (!feels.isNaN()) append("（体感 ${trimNum(feels)}℃）")
            if (!hum.isNaN()) append(" 湿度 ${trimNum(hum)}%")
            if (wind.isNotBlank()) append(" $wind")
            if (aqi >= 0) append(" 空气 $aqi${if (aqiCat.isNotBlank()) "($aqiCat)" else ""}")
        }

        val max = o.optDouble("temp_max", Double.NaN)
        val min = o.optDouble("temp_min", Double.NaN)
        val today = buildString {
            if (!min.isNaN() && !max.isNaN()) append("${trimNum(min)}~${trimNum(max)}℃")
            val fc = o.optJSONArray("forecast")
            if (fc != null && fc.length() > 0) {
                val d = fc.getJSONObject(0)
                val day = d.optString("weather_day", "")
                val night = d.optString("weather_night", "")
                if (day.isNotBlank()) append(" 白天$day")
                if (night.isNotBlank() && night != day) append(" / 夜间$night")
                val pop = d.optInt("pop", -1)
                if (pop >= 0) append(" 降水概率 $pop%")
            }
        }.ifBlank { weather }

        val days = buildList {
            val fc = o.optJSONArray("forecast") ?: return@buildList
            for (i in 1 until minOf(fc.length(), 4)) {
                val d = fc.getJSONObject(i)
                add(
                    "${d.optString("date", "")}：${d.optString("weather_day", "")}，${
                        trimNum(d.optDouble("temp_min", Double.NaN))
                    }~${trimNum(d.optDouble("temp_max", Double.NaN))}℃ 降水概率 ${d.optInt("pop", 0)}%"
                )
            }
        }

        WeatherSrc(
            name = "UAPI",
            place = place,
            province = province,
            now = now,
            today = today,
            days = days,
            note = "数据时间：${o.optString("report_time", "-")}"
        )
    }.getOrNull()

    /* 官方（中国气象局 / 中央气象台） ---------------------------------------- */

    /** 省级代码：nmc.cn 的 /rest/province 一览，硬编码省事，不必每次多打一次请求。 */
    private val NMC_PROVINCES = mapOf(
        "北京" to "ABJ", "天津" to "ATJ", "河北" to "AHE", "山西" to "ASX", "内蒙古" to "ANM",
        "辽宁" to "ALN", "吉林" to "AJL", "黑龙江" to "AHL", "上海" to "ASH", "江苏" to "AJS",
        "浙江" to "AZJ", "安徽" to "AAH", "福建" to "AFJ", "江西" to "AJX", "山东" to "ASD",
        "河南" to "AHA", "湖北" to "AHB", "湖南" to "AHN", "广东" to "AGD", "广西" to "AGX",
        "海南" to "AHI", "重庆" to "ACQ", "四川" to "ASC", "贵州" to "AGZ", "云南" to "AYN",
        "西藏" to "AXZ", "陕西" to "ASN", "甘肃" to "AGS", "青海" to "AQH", "宁夏" to "ANX",
        "新疆" to "AXJ", "香港" to "AXG", "澳门" to "AAM", "台湾" to "ATW"
    )

    private fun nmcProvinceCode(province: String): String? {
        val p = bare(province)
        if (p.isBlank()) return null
        NMC_PROVINCES[p]?.let { return it }
        return NMC_PROVINCES.entries.firstOrNull { p.startsWith(it.key) || it.key.startsWith(p) }?.value
    }

    /**
     * 官方数据走中央气象台（www.nmc.cn，中国气象局直属），因为 data.cma.cn 的接口必须先注册实名账号、
     * 申请开通后才能拿到 userId/密码，没有匿名入口；nmc.cn 是同一套数据的对外发布页。
     * 先按省拉城市表，再按「区县 → 城市 → 定海（舟山）」这种括号写法依次匹配站点。
     */
    private fun nmcWeather(city: String, district: String, province: String): WeatherSrc? = runCatching {
        val prov = nmcProvinceCode(province) ?: return null
        val stations = JSONArray(get("https://www.nmc.cn/rest/province/$prov") ?: return null)
        if (stations.length() == 0) return null

        fun codeOf(name: String): String? {
            if (name.isBlank()) return null
            val n = bare(name)
            val best = (0 until stations.length())
                .map { stations.getJSONObject(it) }
                .firstOrNull { st ->
                    val c = st.optString("city", "")
                    val cb = bare(c)
                    cb == n || c.contains(name) || cb.contains(n)
                }
            return best?.optString("code")
        }

        val stationCode = codeOf(district) ?: codeOf(city) ?: return null
        val root = JSONObject(get("https://www.nmc.cn/rest/weather?stationid=$stationCode") ?: return null)
        val data = root.optJSONObject("data") ?: return null
        val real = data.optJSONObject("real") ?: return null
        val st = real.optJSONObject("station")
        val w = real.optJSONObject("weather")
        val wind = real.optJSONObject("wind")

        val temp = w?.optDouble("temperature", Double.NaN) ?: Double.NaN
        val feels = w?.optDouble("feelst", Double.NaN) ?: Double.NaN
        val hum = w?.optDouble("humidity", Double.NaN) ?: Double.NaN
        val info = w?.optString("info", "").orEmpty().let { if (it == "-" || it == "9999") "" else it }
        val windText = (wind?.optString("direct", "").orEmpty() + wind?.optString("power", "").orEmpty())

        val now = buildString {
            if (info.isNotBlank()) append(info) else append("实况")
            if (!temp.isNaN() && temp < 999) append(" ${trimNum(temp)}℃")
            if (!feels.isNaN() && feels < 999) append("（体感 ${trimNum(feels)}℃）")
            if (!hum.isNaN() && hum <= 100) append(" 湿度 ${trimNum(hum)}%")
            if (windText.isNotBlank()) append(" $windText")
        }

        val detail = data.optJSONObject("predict")?.optJSONArray("detail")
        val today = buildString {
            if (detail != null && detail.length() > 0) {
                val d = detail.getJSONObject(0)
                val dayW = d.optJSONObject("day")?.optJSONObject("weather")
                val nightW = d.optJSONObject("night")?.optJSONObject("weather")
                val maxT = dayW?.optString("temperature", "").orEmpty()
                val minT = nightW?.optString("temperature", "").orEmpty()
                if (minT.isNotBlank() && maxT.isNotBlank()) append("$minT~$maxT℃ ")
                dayW?.optString("info", "")?.takeIf { it.isNotBlank() }?.let { append("白天$it") }
                nightW?.optString("info", "")?.takeIf { it.isNotBlank() && it != dayW?.optString("info") }
                    ?.let { append(" / 夜间$it") }
            }
        }.ifBlank { "暂无预报" }

        val days = buildList {
            if (detail == null) return@buildList
            for (i in 1 until minOf(detail.length(), 4)) {
                val d = detail.getJSONObject(i)
                val dayW = d.optJSONObject("day")?.optJSONObject("weather")
                val nightW = d.optJSONObject("night")?.optJSONObject("weather")
                add(
                    "${d.optString("date", "")}：${dayW?.optString("info", "").orEmpty()}，${
                        nightW?.optString("temperature", "").orEmpty()
                    }~${dayW?.optString("temperature", "").orEmpty()}℃"
                )
            }
        }

        val warn = real.optJSONObject("warn")?.optString("alert", "")
        WeatherSrc(
            name = "中央气象台（中国气象局）",
            place = listOf(st?.optString("province", "").orEmpty(), st?.optString("city", "").orEmpty())
                .filter { it.isNotBlank() }.joinToString(" "),
            province = province,
            now = now,
            today = today,
            days = days,
            note = "发布时间：${real.optString("publish_time", "-")}" +
                if (!warn.isNullOrBlank() && warn != "9999") "；预警：$warn" else ""
        )
    }.getOrNull()

    /* 对比 ------------------------------------------------------------------ */

    private fun compareFacts(a: WeatherSrc, b: WeatherSrc): String = buildString {
        appendLine("【来源一 UAPI】${a.place}")
        appendLine("现在：${a.now}")
        appendLine("今天：${a.today}")
        a.days.forEach { appendLine("  $it") }
        appendLine(a.note)
        appendLine()
        appendLine("【来源二 ${b.name}】${b.place}")
        appendLine("现在：${b.now}")
        appendLine("今天：${b.today}")
        b.days.forEach { appendLine("  $it") }
        appendLine(b.note)
        appendLine()
        append(diffLine(a, b))
    }

    /** 先本地算一遍分歧，模型不给力时也能看到「两源差多少」。 */
    private fun diffLine(a: WeatherSrc, b: WeatherSrc): String {
        val ta = Regex("(-?\\d+(?:\\.\\d+)?)℃").find(a.now)?.groupValues?.get(1)?.toDoubleOrNull()
        val tb = Regex("(-?\\d+(?:\\.\\d+)?)℃").find(b.now)?.groupValues?.get(1)?.toDoubleOrNull()
        val sameWeather = Regex("^(\\S+?)\\s").find(a.now)?.groupValues?.get(1) ==
            Regex("^(\\S+?)\\s").find(b.now)?.groupValues?.get(1)
        return buildString {
            append("差异：")
            if (ta != null && tb != null) {
                val d = kotlin.math.abs(ta - tb)
                append("实况温度相差 ${"%.1f".format(d)}℃")
                append(if (d >= 2) "（偏大，建议以下面结论为准并留意更新时间）；" else "；")
            } else {
                append("温度缺一项；")
            }
            append(if (sameWeather) "天气现象一致。" else "天气现象不一致。")
        }
    }

    private suspend fun compareSummary(args: String, factual: String): String? {
        val prompt = buildString {
            appendLine("下面是同一个地点、同一时刻两个来源的天气数据。")
            appendLine("要求：先用一句话给结论（以「中央气象台」为准），再列 2~3 条关键信息（温度/天气/降水），")
            appendLine("如果两个来源温度差 ≥2℃ 或天气现象不一致，明确点出差异并说明以哪个为准。不要编数据，不超过 180 字。")
            appendLine("用户问的是：$args")
            appendLine()
            append(factual.take(2600))
        }
        return runCatching { complete(prompt, 360) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun trimNum(v: Double): String =
        if (v.isNaN()) "-" else if (v == v.toInt().toDouble()) v.toInt().toString() else "%.1f".format(v)

    private data class Place(
        val name: String,
        val admin: String,
        val lat: Double,
        val lon: Double,
        val score: Int = 0
    ) {
        val label: String get() = listOf(admin, name).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    }

    /**
     * 中文地名在 Open-Meteo 的索引里不完整（「嵊泗县」直接查不到，「舟山市」会命中浙江金华的一个小村），
     * 所以顺序是：区县 → 去后缀的区县 → 城市 → 去后缀的城市 → 拼音（让模型转）→ OSM。
     * 每一轮都要求「像样的候选」，也就是 PPLA/PPLC 级、或者带人口的，避免偏远村名冒充城市。
     */
    private suspend fun locate(district: String, city: String): Place? {
        val candidates = LinkedHashSet<String>()
        fun add(raw: String) {
            val q = raw.trim()
            if (q.isBlank()) return
            candidates += q
            val stripped = q
                .replace(Regex("(特别行政区|自治区|自治州|自治县|新区|地区|省|市|县|区|旗)$"), "")
                .trim()
            if (stripped.isNotBlank() && stripped != q) candidates += stripped
        }
        add(district)
        add(city)
        if (candidates.isEmpty()) return null

        val weak = mutableListOf<Place>()
        for (q in candidates) {
            val p = geocode(q, minScore = 55) ?: continue
            if (matches(p, city, district)) return p
            weak += p
        }

        // 中文名全军覆没：让模型给出拼音再试（嵊泗 → Shengsi，会命中「嵊泗列岛」）。
        val pinyin = candidates.mapNotNull { pinyinOf(it) }.distinct()
        for (q in pinyin) {
            val p = geocode(q, minScore = 45) ?: continue
            if (matches(p, city, district)) return p
            weak += p
        }

        for (q in candidates + pinyin) {
            geocodeOsm(q)?.let { return it }
        }

        // 一个都不像：宁可给出最高分的候选，也好过直接说查不到。
        return weak.maxByOrNull { it.score }
    }

    /**
     * 候选是否落在用户说的这座城市里 —— 只看行政区划，不看名字。
     * 「舟山」在 Open-Meteo 里会命中浙江金华的舟山村，名字一模一样，只有 admin 字段能分辨。
     */
    private fun matches(p: Place, city: String, district: String): Boolean {
        val c = bare(city)
        val d = bare(district)
        if (c.isBlank() && d.isBlank()) return true
        val admin = p.admin
        if (c.isNotBlank() && admin.contains(c)) return true
        if (d.isNotBlank() && admin.contains(d)) return true
        return false
    }

    private fun bare(s: String): String =
        s.trim().replace(Regex("(特别行政区|自治区|自治州|自治县|新区|地区|省|市|县|区|旗)$"), "").trim()

    /** 让模型把地名转成不带声调的拼音；没有可用模型就返回 null。 */
    private suspend fun pinyinOf(name: String): String? {
        val out = complete(
            "把下面的中国地名转换成不带声调的拼音，只输出拼音，不要解释、不要标点。\n$name",
            32
        ).trim()
        if (out.isBlank()) return null
        val clean = out.lineSequence().first().filter { it.isLetter() || it == ' ' }.trim()
        return clean.takeIf { it.length in 2..40 && it.any { c -> c.isLetter() } }
    }

    /** OpenStreetMap Nominatim：中文地名更全，规范 UA 是它的使用前提。 */
    private fun geocodeOsm(q: String): Place? = runCatching {
        val url = "https://nominatim.openstreetmap.org/search?q=" + URLEncoder.encode(q, "UTF-8") +
            "&format=jsonv2&limit=1&accept-language=zh-CN,zh"
        val arr = JSONArray(get(url) ?: return null)
        if (arr.length() == 0) return null
        val o = arr.getJSONObject(0)
        val lat = o.optString("lat", "").toDoubleOrNull() ?: return null
        val lon = o.optString("lon", "").toDoubleOrNull() ?: return null
        val parts = o.optString("display_name", q).split(",").map { it.trim() }.filter { it.isNotBlank() }
        Place(
            name = parts.firstOrNull() ?: q,
            admin = parts.drop(1).take(2).joinToString(" "),
            lat = lat,
            lon = lon
        )
    }.getOrNull()

    /** 地名可信度：省会/地级市 > 县级 > 普通村名。 */
    private fun rank(o: JSONObject): Int {
        val code = o.optString("feature_code", "")
        val pop = o.optInt("population", 0)
        val base = when {
            code.startsWith("PPLC") -> 100
            code.startsWith("PPLA") -> 90 - (code.lastOrNull()?.digitToIntOrNull() ?: 0)
            code.startsWith("ADM1") -> 85
            code.startsWith("ADM2") -> 80
            code.startsWith("ISL") -> 55
            code.startsWith("PPL") -> 45
            else -> 20
        }
        return base + if (pop > 0) 10 else 0
    }

    private fun geocode(q: String, minScore: Int): Place? = runCatching {
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=" +
            URLEncoder.encode(q, "UTF-8") + "&count=10&language=zh&format=json"
        val arr = JSONObject(get(url) ?: return null).optJSONArray("results") ?: return null
        val best = (0 until arr.length())
            .map { arr.getJSONObject(it) }
            .maxByOrNull { rank(it) }
            ?: return null
        val score = rank(best)
        if (score < minScore) return null
        Place(
            name = best.optString("name", q),
            admin = listOf(best.optString("admin1", ""), best.optString("admin2", ""))
                .filter { it.isNotBlank() && it != best.optString("name") }
                .joinToString(" "),
            lat = best.optDouble("latitude", 0.0),
            lon = best.optDouble("longitude", 0.0),
            score = score
        )
    }.getOrNull()

    private data class Day(val date: String, val text: String, val min: Int, val max: Int)
    private data class Forecast(
        val nowText: String,
        val todayText: String,
        val days: List<Day>,
        val updatedAt: String
    )

    private fun forecast(place: Place): Forecast? = runCatching {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${place.lat}&longitude=${place.lon}" +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m,precipitation" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&timezone=Asia%2FShanghai&forecast_days=3"
        val root = JSONObject(get(url) ?: return null)

        val cur = root.optJSONObject("current")
        val code = cur?.optInt("weather_code", -1) ?: -1
        val temp = cur?.optDouble("temperature_2m", Double.NaN) ?: Double.NaN
        val feels = cur?.optDouble("apparent_temperature", Double.NaN) ?: Double.NaN
        val hum = cur?.optInt("relative_humidity_2m", -1) ?: -1
        val wind = cur?.optDouble("wind_speed_10m", Double.NaN) ?: Double.NaN
        val rain = cur?.optDouble("precipitation", 0.0) ?: 0.0

        val nowText = buildString {
            append(describe(code))
            if (!temp.isNaN()) append("，${temp.roundToInt()}℃")
            if (!feels.isNaN()) append("（体感 ${feels.roundToInt()}℃）")
            if (hum >= 0) append("，湿度 $hum%")
            if (!wind.isNaN()) append("，风速 ${wind.roundToInt()} km/h")
            if (rain > 0) append("，降水 ${rain}mm")
        }

        val daily = root.optJSONObject("daily")
        val dates = daily?.optJSONArray("time")
        val codes = daily?.optJSONArray("weather_code")
        val maxs = daily?.optJSONArray("temperature_2m_max")
        val mins = daily?.optJSONArray("temperature_2m_min")
        val probs = daily?.optJSONArray("precipitation_probability_max")

        val days = mutableListOf<Day>()
        if (dates != null) {
            for (i in 0 until dates.length()) {
                days += Day(
                    date = dates.optString(i),
                    text = describe(codes?.optInt(i, -1) ?: -1) +
                        (probs?.optInt(i, -1)?.takeIf { it >= 0 }?.let { "，降水概率 $it%" } ?: ""),
                    min = mins?.optDouble(i, Double.NaN)?.takeIf { !it.isNaN() }?.roundToInt() ?: 0,
                    max = maxs?.optDouble(i, Double.NaN)?.takeIf { !it.isNaN() }?.roundToInt() ?: 0
                )
            }
        }

        val today = days.firstOrNull()?.let { "${it.text}，${it.min}~${it.max}℃" } ?: "暂无"
        Forecast(nowText, today, days, root.optString("generationtime_ms", "").let { "实时" })
    }.getOrNull()

    /** WMO weather code → 中文。 */
    private fun describe(code: Int): String = when (code) {
        0 -> "晴"
        1 -> "晴间多云"
        2 -> "多云"
        3 -> "阴"
        45, 48 -> "有雾"
        51, 53, 55 -> "毛毛雨"
        56, 57 -> "冻毛毛雨"
        61 -> "小雨"
        63 -> "中雨"
        65 -> "大雨"
        66, 67 -> "冻雨"
        71 -> "小雪"
        73 -> "中雪"
        75 -> "大雪"
        77 -> "雪粒"
        80 -> "阵雨"
        81 -> "强阵雨"
        82 -> "暴雨"
        85, 86 -> "阵雪"
        95 -> "雷阵雨"
        96, 99 -> "雷阵雨伴冰雹"
        else -> "未知天气($code)"
    }

    /* --------------------------------------------------------------- 其它来源 */

    private suspend fun search(plugin: CustomPlugin, args: String): PluginResult {
        if (args.isBlank()) return PluginResult(plugin.usage.ifBlank { "请输入 ${plugin.trigger} 关键词" }, plugin.buttons, ok = false)
        val cfg = container.searchConfig()
        val hits = container.web.search(args, cfg, 4)
        if (hits.isEmpty()) {
            return PluginResult("没搜到「$args」的结果。", plugin.buttons, ok = false)
        }
        val factual = container.web.formatForPrompt(args, hits)
        val text = style(plugin, args, factual) ?: factual
        return PluginResult(text, plugin.buttons)
    }

    private suspend fun httpSource(plugin: CustomPlugin, args: String): PluginResult {
        if (plugin.url.isBlank()) return PluginResult("这个插件没有配置 URL。", plugin.buttons, ok = false)
        val words = args.split(Regex("[\\s,，]+")).filter { it.isNotBlank() }
        // 这几处编码包一层 Dispatchers.IO，是为了消掉 IDE 的
        // 「可能在非阻塞上下文中使用阻塞调用」提示；run() 本身已经跑在
        // Dispatchers.IO 里，这里算是双保险。
        val url = plugin.url
            .replace("{q}", withContext(Dispatchers.IO) {
                URLEncoder.encode(args, "UTF-8")
            })
            .replace("{city}", withContext(Dispatchers.IO) {
                URLEncoder.encode(words.getOrNull(0).orEmpty(), "UTF-8")
            })
            .replace("{district}",
                withContext(Dispatchers.IO) {
                    URLEncoder.encode(words.getOrNull(1).orEmpty(), "UTF-8")
                })

        val body = get(url) ?: return PluginResult("接口没有响应：$url", plugin.buttons, ok = false)
        val factual = body.take(3000)
        val text = style(plugin, args, factual) ?: factual
        return PluginResult(text, plugin.buttons)
    }

    private suspend fun modelOnly(plugin: CustomPlugin, args: String): PluginResult {
        if (args.isBlank()) return PluginResult(plugin.usage.ifBlank { "请输入 ${plugin.trigger} 内容" }, plugin.buttons, ok = false)
        val prompt = buildString {
            appendLine(plugin.style.ifBlank { "直接回答，简洁一点。" })
            appendLine()
            append("用户输入：$args")
        }
        val out = complete(prompt, 480)
        return if (out.isBlank()) PluginResult("模型没有返回内容。", plugin.buttons, ok = false)
        else PluginResult(out, plugin.buttons)
    }

    /* --------------------------------------------------------------- 工具 */

    /** 让模型按插件风格复述数据；没有可用模型时返回 null，调用方退回原始数据。 */
    private suspend fun style(plugin: CustomPlugin, args: String, factual: String): String? {
        val prompt = buildString {
            appendLine("下面是刚刚查询到的真实数据，请按要求的风格把它讲给用户。")
            appendLine("（现在时间：" + container.timeLine() + "）")
            appendLine("要求：${plugin.style.ifBlank { "用中文，简洁，直接给结论。" }}")
            appendLine("不要编造数据里没有的数字；如果数据缺失就说不确定。")
            appendLine()
            appendLine("用户输入：$args")
            appendLine("数据：")
            append(factual.take(2600))
        }
        val out = complete(prompt, 420)
        return out.takeIf { it.isNotBlank() }
    }

    private suspend fun complete(prompt: String, maxTokens: Int): String {
        val remote = container.activeRemote
        if (remote != null) {
            val sb = StringBuilder()
            val text = container.remote.chat(
                ep = remote,
                systemPrompt = container.settings.value.systemPrompt,
                messages = listOf("user" to prompt),
                temperature = 0.4f,
                maxTokens = maxTokens,
                onToken = { sb.append(it) }
            )
            val out = text.ifBlank { sb.toString() }
            if (out.isNotBlank()) return clean(out)
        }

        if (!container.engine.state.value.loaded) return ""
        val settings = container.settings.value
        var out = ""
        runCatching {
            container.engine.generate(
                listOf(ChatMessage(role = "user", content = prompt)),
                settings.copy(maxTokens = maxTokens, temperature = 0.4f)
            ) { }
        }.onSuccess { out = it.first }
        return clean(out)
    }

    private fun clean(raw: String): String = raw.replace(Regex("(?s)```.*?```"), "")
        .replace(Regex("<[^>]{0,40}>"), "")
        .trim()

    private fun get(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AstrLocal/1.5 (Android)")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body.string()
        }
    }.getOrNull()
}
