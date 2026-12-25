package pl.szybkatv.core

/** Dictionary of countries and languages found in names on IPTV playlists. */
object Regions {
    private class R(val code: String, val label: String, val codes: String, val words: String = "")

    private val all = listOf(
        R("PL", "Polska", "PL POL", "poland polska polski polskie polish polen 波兰"),
        R("EN", "Angielski / Wielka Brytania", "EN ENG UK GB", "english england angielski angielskie britain 英国 英语"),
        R("US", "USA", "US USA", "america american 美国"),
        R("CA", "Kanada", "CA CAN", "canada 加拿大"),
        R("AU", "Australia", "AU AUS NZ", "australia"),
        R("IE", "Irlandia", "IE IRL", "ireland"),
        R("DE", "Niemcy / Austria / Szwajcaria", "DE GER DEU AT CH", "germany deutschland german niemcy austria switzerland 德国"),
        R("FR", "Francja", "FR FRA", "france french francja francais 法国"),
        R("ES", "Hiszpania", "ES ESP SPA", "spain spanish espana hiszpania 西班牙"),
        R("LAT", "Ameryka Łacińska", "LAT LATAM MX ARG CO CL PE", "latino latina latam mexico argentina colombia chile"),
        R("IT", "Włochy", "IT ITA", "italy italia italian wlochy 意大利"),
        R("PT", "Portugalia", "PT POR", "portugal portuguese portugalia 葡萄牙"),
        R("BR", "Brazylia", "BR BRA", "brazil brasil 巴西"),
        R("NL", "Holandia", "NL NLD", "netherlands holland dutch nederland holandia 荷兰"),
        R("BE", "Belgia", "BE BEL", "belgium belgique 比利时"),
        R("TR", "Turcja", "TR TUR", "turkey turkish turkiye turk turcja 土耳其"),
        R("AR", "Arabski", "AR ARA ARAB OSN KSA UAE EGY", "arabic arab arabski 阿拉伯"),
        R("RO", "Rumunia", "RO ROU ROM", "romania romanian 罗马尼亚"),
        R("HU", "Węgry", "HU HUN", "hungary hungarian magyar wegry 匈牙利"),
        R("CZ", "Czechy", "CZ CZE", "czech czechy czechia 捷克"),
        R("SK", "Słowacja", "SK SVK", "slovakia slovak slowacja"),
        R("RU", "Rosja", "RU RUS", "russia russian rosja 俄罗斯"),
        R("UA", "Ukraina", "UA UKR", "ukraine ukrainian ukraina 乌克兰"),
        R("GR", "Grecja", "GR GRE", "greece greek grecja 希腊"),
        R("AL", "Albania", "AL ALB", "albania albanian"),
        R("BG", "Bułgaria", "BG BUL", "bulgaria bulgarian"),
        R("EXYU", "Bałkany (ex-YU)", "EXYU YU RS SRB HR CRO BA BIH SI SLO MK MNE", "exyu serbia croatia bosnia slovenia macedonia montenegro balkan"),
        R("SE", "Szwecja", "SE SWE", "sweden swedish szwecja 瑞典"),
        R("NO", "Norwegia", "NO NOR", "norway norwegian norwegia"),
        R("DK", "Dania", "DK DEN DNK", "denmark danish dania 丹麦"),
        R("FI", "Finlandia", "FI FIN", "finland finnish finlandia"),
        R("NORDIC", "Skandynawia", "NORDIC SCAN", "nordic scandinavia"),
        R("IN", "Indie", "IN IND HIN", "india indian hindi tamil telugu punjabi malayalam bollywood 印度"),
        R("PK", "Pakistan", "PK PAK", "pakistan urdu"),
        R("IR", "Iran", "IR IRN PER", "iran persian farsi"),
        R("KU", "Kurdyjski", "KU KRD KURD", "kurdish kurdistan"),
        R("IL", "Izrael", "IL ISR", "israel hebrew"),
        R("CN", "Chiny", "CN CHN ZH", "china chinese chiny mandarin cctv 中国 央视 卫视 国产 大陆 国语"),
        R("HK", "Hongkong", "HK HKG", "hongkong cantonese 香港 粤语 港剧"),
        R("TW", "Tajwan", "TW TWN", "taiwan 台湾 臺灣"),
        R("JP", "Japonia", "JP JPN", "japan japanese japonia 日本 日剧"),
        R("KR", "Korea", "KR KOR", "korea korean 韩国 韩剧"),
        R("VN", "Wietnam", "VN VIE", "vietnam vietnamese 越南"),
        R("TH", "Tajlandia", "TH THA", "thailand thai 泰国"),
        R("PH", "Filipiny", "PH PHL", "philippines filipino"),
        R("ID", "Indonezja", "ID IDN", "indonesia 印尼"),
        R("MY", "Malezja", "MY MYS", "malaysia 马来西亚"),
        R("AF", "Afryka", "AF AFR", "africa african afryka 非洲"),
        R("MULTI", "Wiele języków", "MULTI", "multilang multisub multi"),
    )

    private val byCode = HashMap<String, String>()
    private val byWord = HashMap<String, String>()
    private val hanWords = ArrayList<Pair<String, String>>()
    private val labels = HashMap<String, String>()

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

    fun label(code: String) = labels[code] ?: if (code.isEmpty()) "Nieokreślony" else code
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
