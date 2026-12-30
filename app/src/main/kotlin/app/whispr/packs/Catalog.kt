package app.whispr.packs

/** A language the recogniser can write, as [code] in [pack]. */
data class Language(val code: String, val name: String, val nativeName: String, val pack: Pack, val note: String = "")

/** A downloadable model file, checked against [sha256] as it is downloaded, and unpacked if it is [zipped]. */
data class Pack(val id: String, val bytes: Long, val sha256: String, val url: String, val zipped: Boolean, val suffix: String = "") {
    /** The checksum is part of the name, so that a new release never meets an old file. */
    val fileName get() = "$id-${sha256.take(8)}$suffix"
}

object Catalog {
    /** TelegramMessenger/TinyASR at a fixed revision (Apache-2.0). */
    private const val SOURCE = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models"
    private fun speech(id: String, bytes: Long, sha256: String) = Pack(id, bytes, sha256, "$SOURCE/$id.tzf.gz", true, ".tzf")

    private val english = speech("en-ru-uk", 33_400_935, "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53")
    private val hindi = speech("hi-mr-ur", 31_845_582, "e3e961db0dfb0fc7508b70015280a1e7aae97d5a458840ca08b7d475e59a94ed")
    private val arabic = speech("ar", 31_288_180, "ab77dcb6a17fd2b4b0d0ecf1534f6b1147ab28dbabcd6e5a4c4340bdd5eeb4e3")
    private val spanish = speech("en-es-it-pt", 32_201_841, "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20")
    private val persian = speech("en-fa", 30_111_631, "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411")
    private val french = speech("fr-de", 32_274_593, "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226")
    private val malay = speech("id-ms", 31_307_736, "5f4dc3a9a59b4ffbac3dfcef3cbd487c1859cb3967f38c1400e7a85230ae7eac")
    private val polish = speech("pl-cs-sk", 31_813_763, "66ecf9a7b787e9dc77e8b1eb56357e38f309101ea8c531825b34961f8da891fd")
    private val turkish = speech("tr-az", 31_313_496, "8c24de3262e4615cb0734a32be7ebf9e48eaddf60d9a9bfd4f95d16bb0691a78")

    /** The first three are what the app is made for; each of the others was tried with recorded speech. */
    val languages = listOf(
        Language("en", "English", "English", english),
        Language("hi", "Hindi", "हिन्दी", hindi, "English words stay in English letters"),
        Language("hi-Deva", "Hindi, Devanagari only", "हिन्दी", hindi, "Everything in Devanagari"),
        Language("mr", "Marathi", "मराठी", hindi, "English words stay in English letters"),
        Language("mr-Deva", "Marathi, Devanagari only", "मराठी", hindi, "Everything in Devanagari"),
        Language("ur", "Urdu", "اردو", hindi),
        Language("ar", "Arabic", "العربية", arabic),
        Language("az", "Azerbaijani", "Azərbaycanca", turkish),
        Language("cs", "Czech", "Čeština", polish),
        Language("fr", "French", "Français", french),
        Language("de", "German", "Deutsch", french),
        Language("id", "Indonesian", "Bahasa Indonesia", malay),
        Language("it", "Italian", "Italiano", spanish),
        Language("ms", "Malay", "Bahasa Melayu", malay),
        Language("fa", "Persian", "فارسی", persian),
        Language("pl", "Polish", "Polski", polish),
        Language("pt", "Portuguese", "Português", spanish),
        Language("ru", "Russian", "Русский", english),
        Language("sk", "Slovak", "Slovenčina", polish),
        Language("es", "Spanish", "Español", spanish),
        Language("tr", "Turkish", "Türkçe", turkish),
        Language("uk", "Ukrainian", "Українська", english),
    )
    val packs = languages.map { it.pack }.distinct()

    fun language(code: String): Language? = languages.firstOrNull { it.code == code }

    /** Two spellings of one language sound the same, so only one of them can be listened for. */
    fun sameSpeech(a: String, b: String) = a.substringBefore('-') == b.substringBefore('-')
}
