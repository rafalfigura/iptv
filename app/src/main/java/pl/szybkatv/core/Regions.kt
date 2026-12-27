package pl.szybkatv.core

import pl.szybkatv.R
import pl.szybkatv.tr

/** Dictionary of countries and languages found in names on IPTV playlists. */
object Regions {
    private class Land(val code: String, val label: Int, val codes: String, val words: String = "")

    private val all = listOf(
        Land("PL", R.string.region_pl, "PL POL", "poland polska polski polskie polish polen 波兰"),
        Land("EN", R.string.region_en, "EN ENG UK GB", "english england angielski angielskie britain 英国 英语"),
        Land("US", R.string.region_us, "US USA", "america american 美国"),
        Land("CA", R.string.region_ca, "CA CAN", "canada 加拿大"),
        Land("AU", R.string.region_au, "AU AUS NZ", "australia"),
        Land("IE", R.string.region_ie, "IE IRL", "ireland"),
        Land("DE", R.string.region_de, "DE GER DEU AT CH", "germany deutschland german niemcy austria switzerland 德国"),
        Land("FR", R.string.region_fr, "FR FRA", "france french francja francais 法国"),
        Land("ES", R.string.region_es, "ES ESP SPA", "spain spanish espana hiszpania 西班牙"),
        Land("LAT", R.string.region_lat, "LAT LATAM MX ARG CO CL PE", "latino latina latam mexico argentina colombia chile"),
        Land("IT", R.string.region_it, "IT ITA", "italy italia italian wlochy 意大利"),
        Land("PT", R.string.region_pt, "PT POR", "portugal portuguese portugalia 葡萄牙"),
        Land("BR", R.string.region_br, "BR BRA", "brazil brasil 巴西"),
        Land("NL", R.string.region_nl, "NL NLD", "netherlands holland dutch nederland holandia 荷兰"),
        Land("BE", R.string.region_be, "BE BEL", "belgium belgique 比利时"),
        Land("TR", R.string.region_tr, "TR TUR", "turkey turkish turkiye turk turcja 土耳其"),
        Land("AR", R.string.region_ar, "AR ARA ARAB OSN KSA UAE EGY", "arabic arab arabski 阿拉伯"),
        Land("RO", R.string.region_ro, "RO ROU ROM", "romania romanian 罗马尼亚"),
        Land("HU", R.string.region_hu, "HU HUN", "hungary hungarian magyar wegry 匈牙利"),
        Land("CZ", R.string.region_cz, "CZ CZE", "czech czechy czechia 捷克"),
        Land("SK", R.string.region_sk, "SK SVK", "slovakia slovak slowacja"),
        Land("RU", R.string.region_ru, "RU RUS", "russia russian rosja 俄罗斯"),
        Land("UA", R.string.region_ua, "UA UKR", "ukraine ukrainian ukraina 乌克兰"),
        Land("GR", R.string.region_gr, "GR GRE", "greece greek grecja 希腊"),
        Land("AL", R.string.region_al, "AL ALB", "albania albanian"),
        Land("BG", R.string.region_bg, "BG BUL", "bulgaria bulgarian"),
        Land("EXYU", R.string.region_exyu, "EXYU YU RS SRB HR CRO BA BIH SI SLO MK MNE", "exyu serbia croatia bosnia slovenia macedonia montenegro balkan"),
        Land("SE", R.string.region_se, "SE SWE", "sweden swedish szwecja 瑞典"),
        Land("NO", R.string.region_no, "NO NOR", "norway norwegian norwegia"),
        Land("DK", R.string.region_dk, "DK DEN DNK", "denmark danish dania 丹麦"),
        Land("FI", R.string.region_fi, "FI FIN", "finland finnish finlandia"),
        Land("NORDIC", R.string.region_nordic, "NORDIC SCAN", "nordic scandinavia"),
        Land("IN", R.string.region_in, "IN IND HIN", "india indian hindi tamil telugu punjabi malayalam bollywood 印度"),
        Land("PK", R.string.region_pk, "PK PAK", "pakistan urdu"),
        Land("IR", R.string.region_ir, "IR IRN PER", "iran persian farsi"),
        Land("KU", R.string.region_ku, "KU KRD KURD", "kurdish kurdistan"),
        Land("IL", R.string.region_il, "IL ISR", "israel hebrew"),
        Land("CN", R.string.region_cn, "CN CHN ZH", "china chinese chiny mandarin cctv 中国 央视 卫视 国产 大陆 国语"),
        Land("HK", R.string.region_hk, "HK HKG", "hongkong cantonese 香港 粤语 港剧"),
        Land("TW", R.string.region_tw, "TW TWN", "taiwan 台湾 臺灣"),
        Land("JP", R.string.region_jp, "JP JPN", "japan japanese japonia 日本 日剧"),
        Land("KR", R.string.region_kr, "KR KOR", "korea korean 韩国 韩剧"),
        Land("VN", R.string.region_vn, "VN VIE", "vietnam vietnamese 越南"),
        Land("TH", R.string.region_th, "TH THA", "thailand thai 泰国"),
        Land("PH", R.string.region_ph, "PH PHL", "philippines filipino"),
        Land("ID", R.string.region_id, "ID IDN", "indonesia 印尼"),
        Land("MY", R.string.region_my, "MY MYS", "malaysia 马来西亚"),
        Land("AF", R.string.region_af, "AF AFR", "africa african afryka 非洲"),
        Land("MULTI", R.string.region_multi, "MULTI", "multilang multisub multi"),
    )

    private val byCode = HashMap<String, String>()
    private val byWord = HashMap<String, String>()
    private val hanWords = ArrayList<Pair<String, String>>()
    private val labels = HashMap<String, Int>()

    /** Codes that are also ordinary words, so they count only with a clear separator. */
    private val weak = setOf(
        "IT", "IN", "NO", "US", "AL", "ID", "BE", "MY", "CO", "SI", "CAN", "PER", "FIN", "DEN",
        "IS", "ME", "AT", "PE", "BA", "SCAN", "MULTI", "CH", "CL", "SPA", "POR", "ROM", "KU", "IL", "AF",
    )

    init {
        for (r in all) {
            labels[r.code] = r.label
            r.codes.split(' ').forEach { byCode[it] = r.code }
            r.words.split(' ').filter { it.isNotEmpty() }.forEach {
                if (it[0].code >= 0x2E80) hanWords += it to r.code else byWord[it] = r.code
            }
        }
    }

    fun label(code: String) = labels[code]?.let { tr(it) } ?: if (code.isEmpty()) tr(R.string.region_unknown) else code
    fun code(token: String): String? = byCode[token]
    fun strongCode(token: String): String? = if (token in weak) null else byCode[token]
    fun word(normToken: String): String? = byWord[normToken]
    fun hanWord(text: String): String? = hanWords.firstOrNull { text.contains(it.first) }?.second

    fun byScript(text: String): String {
        var han = false
        for (c in text) {
            val u = c.code
            when {
                u < 0x370 -> continue
                u in 0x3040..0x30FF -> return "JP"
                u in 0xAC00..0xD7AF -> return "KR"
                u in 0x4E00..0x9FFF || u in 0x3400..0x4DBF -> han = true
                u in 0x0600..0x06FF -> return "AR"
                u in 0x0400..0x04FF -> return "RU"
                u in 0x0370..0x03FF -> return "GR"
                u in 0x0590..0x05FF -> return "IL"
                u in 0x0E00..0x0E7F -> return "TH"
            }
        }
        return if (han) "CN" else ""
    }
}
