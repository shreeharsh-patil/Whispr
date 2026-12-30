package app.whispr.packs

/** One direction of translation: a model and the vocabulary that goes with it. */
data class Direction(val from: String, val to: String, val model: Pack, val vocabulary: Pack) {
    val id get() = from + to
    val bytes get() = model.bytes + vocabulary.bytes
}

data class Target(val code: String, val name: String, val nativeName: String)

/**
 * The translation models Mozilla trained for Firefox (MPL-2.0), from Mozilla's server at fixed versions. Each goes to
 * or from English; every one of them was compared with human translations of the FLORES sentences.
 */
object Translations {
    /** What can be written; the languages this app is made for first. */
    val targets = listOf(
        Target("en", "English", "English"),
        Target("hi", "Hindi", "हिन्दी"),
        Target("mr", "Marathi", "मराठी"),
        Target("gu", "Gujarati", "ગુજરાતી"),
        Target("bn", "Bengali", "বাংলা"),
        Target("ta", "Tamil", "தமிழ்"),
        Target("te", "Telugu", "తెలుగు"),
        Target("kn", "Kannada", "ಕನ್ನಡ"),
        Target("ml", "Malayalam", "മലയാളം"),
        Target("ur", "Urdu", "اردو"),
        Target("ar", "Arabic", "العربية"),
        Target("az", "Azerbaijani", "Azərbaycanca"),
        Target("cs", "Czech", "Čeština"),
        Target("fr", "French", "Français"),
        Target("de", "German", "Deutsch"),
        Target("id", "Indonesian", "Bahasa Indonesia"),
        Target("it", "Italian", "Italiano"),
        Target("ms", "Malay", "Bahasa Melayu"),
        Target("fa", "Persian", "فارسی"),
        Target("pl", "Polish", "Polski"),
        Target("pt", "Portuguese", "Português"),
        Target("sk", "Slovak", "Slovenčina"),
        Target("es", "Spanish", "Español"),
        Target("tr", "Turkish", "Türkçe"),
        Target("uk", "Ukrainian", "Українська"),
    )

    fun target(code: String): Target? = targets.firstOrNull { it.code == code }
    fun name(code: String): String = target(code)?.name ?: Catalog.language(code)?.name ?: code

    /** The directions that lead from speech in [from] to [to]: none if that is the same, null if there is no way. */
    fun path(from: String, to: String): List<Direction>? {
        val a = from.substringBefore('-')
        if (a == to) return emptyList()
        val first = if (a == "en") emptyList() else listOf(byId["${a}en"] ?: return null)
        return first + if (to == "en") emptyList() else listOf(byId["en$to"] ?: return null)
    }

    /** All that is needed to translate whatever is spoken in [languages]. */
    fun needed(languages: List<String>, to: String): List<Direction> =
        if (to.isEmpty()) emptyList() else languages.flatMap { path(it, to).orEmpty() }.distinct()

    val directions = listOf(
        direction("hi", "en", 17141051, "c82fd6ed3794b79fb9dde0718a22324502a408a9eca73497b5d0a4b8024ec6de", "fe8b6e35-403a-493d-996a-4842e86cf9b7.bin",
            925436, "9cbc02094ac2ebd75211b3bb6789a9d6fa112ce3c08e897f1645f18b21fbab00", "ab2371ea-810c-4dcb-bedf-35fb9e07696a.spm"),
        direction("mr", "en", 31561787, "7e4ce4102d159b1d0154193859ee36e26232ad6b1bc656fd9de23ebf530d67b0", "20260824134649--ac45fdc7-c614-4e85-a69a-decb526089e8--7fb67214-6c8b-4429-a8ab-17f7323e09b7.bin",
            1009482, "1dbe32811a6f1324bfdd9a0e0fd919730044ee79b59f24b3f36f3e07c69a06ed", "20260824134642--55581873-6baf-4f00-87f8-e87c904e94f9--2477e0db-df20-4ab6-91aa-4df06bc084c1.spm"),
        direction("ur", "en", 31561787, "4915518d1699fb72c390603605d3ead9fb87a8c2f70092089a27df22a7c540d0", "20260831143636--c80e0e9e-11b8-490e-ac35-885ebd75bf48--44e5d656-3384-4e3e-9705-25c3a93e1e8d.bin",
            843115, "48304e0f0e30cd69a0d50f0fc61ba6ac2d75f86bab70d7ee59f7af14099e2e28", "20260831143637--71d7ac59-e756-455f-aaa7-e09b5843a52f--612d91b1-c6fa-4dd1-a4e4-a38aa338e874.spm"),
        direction("ar", "en", 31561787, "7b7af0282dc5f4d8805b9a298c2fa828967e3f09ca10f1942ebeea0b2cfc12fa", "d66f948a-452f-45d4-adc1-e9cb9acb8766.bin",
            860035, "51b4ee3f828d10015464523d0b4f5a6c086b0b2a9bde716a581001cf6c260366", "2dc6ab68-1f3e-4149-9c7c-d3dc1e6f70c3.spm"),
        direction("az", "en", 31561787, "21d16602a6b21738d2f750e918bc369b01d83e3d11d4ad1f9ce0a9c99599f50c", "20261006203147--2191211e-ff91-42b9-bd17-e4e7642745c0--30fd6918-01fc-4dd3-bccd-84eab074a17c.bin",
            835773, "9ae0beed517ad39a95b4e1ae95be4ddfdeba8b004139886d40a3a50874e16aa6", "20261006203138--a3437277-6cc1-4477-baa4-7041d2727825--2f838041-4562-4f03-b83f-c2f024743e23.spm"),
        direction("cs", "en", 31561787, "c815273b31074492eaab0ccd78d33d7ac16f94088707ab2492abaedcb9ee0b75", "23af171d-0de1-4d96-a495-c9aa5a0b503d.bin",
            815154, "ee4b8ce15c8e1237c5f7a2d04741341beb0a5d5c09820f7ec08f13ee2b212755", "862ea69e-6c5e-4a6f-91a4-16d797f8c8aa.spm"),
        direction("fr", "en", 31561787, "15f997bc0d13808b0b0fbd0786e684a3c8a52adcd8071844b76123fdacbf2b90", "8ef78b1c-df6c-49fc-8cae-cf8c0c2a6630.bin",
            814404, "783abf3abe075afdf8d85d233994bef2c3a064e935ab1bed946820aff6ac002a", "11ecb9da-60dd-4b39-aa12-27883099294b.spm"),
        direction("de", "en", 31561787, "3e6f7c2c2425d10824797270b382bee718ff34af2cab9308841c82ca46dc6f20", "f44b1b1b-9df6-4ece-971e-0e5ce96fae54.bin",
            810073, "69f730becafa48e3bb2c244eab66456877c08959a02f2bd5519b5a3088b62f9c", "8ad4d93e-21e6-4862-81d5-c1c3a7d0767b.spm"),
        direction("id", "en", 17141051, "eeed3d8c2c78ec7011b31b2419e1d2dfdf2a7cc0ee0dbb1fcd164c934cb5d328", "411195b7-3320-4390-87b8-47efed847e45.bin",
            772941, "a2dd1462abd17cccbbf3fefc562131f06b293f8ff6a5efad73ebb0176810d835", "a166d34f-91f1-46aa-bd74-3f0698cade5d.spm"),
        direction("it", "en", 31561787, "21b70978ce2f3b4da7a06b5de86a09abe3acd30b9eee1b2ebb3582b9bad790bf", "a6e3de84-6612-4546-a4ef-b658ee23ca08.bin",
            812724, "3ef0211d4ae6db21440892f180f2019fe2bfc110a330ffa9d2eca9665e4f2bc5", "51b5a437-9daa-481e-a9bc-311f2b3f490c.spm"),
        direction("ms", "en", 17141051, "db5c9415591f8a35c5c72046227b9c9398acade5df8afb5e6ac9f11f7d6650d5", "d15b2c97-ea4c-4ee0-b8de-19550aa55401.bin",
            802191, "6db8c20803d5f9c9fff2b6c3950f5bda4a9fa14aaef1d92818f8a3d53fd850f9", "e8f368ab-7594-4357-a0b9-b22e92431d69.spm"),
        direction("fa", "en", 17141051, "aa326306c177e11129de5bfeba518abc499c0b6005492766748a9c9ea6f4c712", "f4aff749-de66-43df-864e-0593eb932a5a.bin",
            843153, "bf36943053883d6c0fc98c2985f676a0a37042e796bad0e3df0a813d9d5393f4", "b6d1420e-9622-4f1f-8997-6731d8a9fd73.spm"),
        direction("pl", "en", 31561787, "06dbab3baa3bbceab746bc6a3bba807878f38536382c03acddf59d3edf3b5d94", "dd8a7ab8-b12f-4ad4-8827-0922510df232.bin",
            821612, "2000f182efa8ce5f69bc3f9e574666b5bc2c0af684eedd32f69d15aa9021ea85", "47b0f4cd-7d3c-4cf5-b7b4-0aecfbdc51f6.spm"),
        direction("pt", "en", 31561787, "7b854f1ec5a485dd33efd7c1bc01dd7d5a57f566957c5e47722af333f0ce9157", "6a2cb71f-cf08-431a-a4a2-22e450750408.bin",
            816726, "d9f46182823d5bbc84201252b2dfcac28f63e561f0ec827ed858f241864c9def", "9f79e7dc-18ca-4ee7-ad79-2935e46b7d9a.spm"),
        direction("ru", "en", 31561787, "aa0efa194b3dbd2da129ba0b8db8ef139126cb0914e57072f62061294746f1e2", "20260901210056--9781ee2a-d15e-4fe8-893d-687193373fff--37b65106-c6cd-4ed2-a28e-3acd72725429.bin",
            952371, "de8af5f87e231ee4016cec4bb482e6b584cb1ca34dcb624fc7b8398f25bb35df", "20260901210058--222363ca-4a98-48a9-9162-65acdffc2572--ba370dc8-709d-42cd-b68c-83b912bd3e38.spm"),
        direction("sk", "en", 17141051, "1686f94838ace314719e945606a09a66dafd40847dd3fd352ad3f7a969aac62f", "280f0757-15d3-48a4-a67f-4af2d3f6c963.bin",
            808082, "7d25655bd15f34d77db5d2cb96a51c7943c5528f37f83b677a09bb0ea4e4f59b", "9082a61c-aaf0-4c44-a8df-1388c5d2de5d.spm"),
        direction("es", "en", 31561787, "4aed7734152ae0045d1a69ae49c86cfda18f53c61f90e95e1d1de1c7c7c3b033", "d7256ea9-7731-4f15-866c-62998eef93b9.bin",
            816054, "5ae254fa9b15aa182e70fd2a6186b1333c63a29a48043a9224c6aa4fcac058ad", "8695cc3d-7897-4c29-808b-bc983a93d1cd.spm"),
        direction("tr", "en", 17140836, "bd18594ac5a7f1d9997e7ea5bd80272082219cf8b1ce604766e4f207eb86abbf", "553d0a23-6940-49f5-8b2e-155b08897db7.bin",
            811353, "ed328e589a3ccd70fd3ce7773fc3c01d8b7b18c687464cacf17fd40a8c0daadd", "b99302c1-af69-4781-930f-d8dec82b8ec9.spm"),
        direction("uk", "en", 17141051, "2e7b8bc9d2569d8b4ae244e964cdc343a0aa3735cc83ecb664be84a37cb45f48", "31e03e41-af47-4de2-9420-f6fd206e0114.bin",
            886410, "8b51480dfc4ca2d7a08d2bfdaa9e57353ca97e6cf3d5f9aba4c0179d3665bfc0", "3155c3f0-b486-40f3-bfdd-1b3b734cc171.spm"),
        direction("en", "hi", 17141051, "18682fa6aa1c1b2f78a6fcbcb354755094d623e65436ef7821720c5213e11a49", "32ad63e2-0283-4c87-8fa8-d843c322c87b.bin",
            925360, "8017cbf812bae400794c424699b89de90db06ac7a4ca67a420013a9f68b270c1", "5d4cb145-1f61-4913-973f-d7643c06b917.spm"),
        direction("en", "mr", 31561787, "1520f77c2f1c703b6148e4452b376ac28aec1e63c467eedec8a986864827ce8c", "20260824134729--07838b7f-0536-4c3f-8315-d68b59e31267--2df02735-8195-4429-8849-e0b52b633b74.bin",
            1009700, "f71f279069e19a9a9317fd4fcbdffa6b2c621ee6fcaa369a92046fb7fb572735", "20260824134722--c5f546d6-9229-457d-aed8-2d36f9abc6d0--2605c853-2e7d-4ea1-88fb-ed24c86c1117.spm"),
        direction("en", "gu", 17141051, "0f2c8bc7f13ecb9b89459e8fd9af6d8736e0f6b1c8f8a80f747fcdc030d0a588", "a2576987-0797-4a60-a266-5f155d067135.bin",
            965095, "74ce11b041bfc527eedded78594498419c781c81a3fcb3384a3485af70cc2325", "1aca3a35-aa44-4893-a1da-355b5a4108bf.spm"),
        direction("en", "bn", 17141051, "b63c8d5f8fdc1fcb8bbb2d20c751faab94af67ee1822427665119c93a11f6596", "9a2075cf-632f-4ecb-80ab-3d35a0e400d3.bin",
            981226, "8895bebb290adc2a5ef46710d81be13d341883a8c6c233e0c060f968df0deef4", "63327f5f-9489-4757-a90a-a0f2b43f78e1.spm"),
        direction("en", "ta", 31561787, "83266ea604611756d1c3c358d7bed1fdf79a646c1f701b42c1db501c237c0f3b", "20260715140532--7019230f-6fcc-43eb-b800-ef36471354ae--0cee705e-78e5-4065-a867-f97fc24c0fea.bin",
            1097357, "c4fd3cbcec4e7c8a80b7c0656092fb482b9f266b1e8c6cb171f81af394f0f899", "20260715140526--b4aaebba-4117-45f2-8acd-45a665cb0308--df414eec-8420-499b-94af-efc2a97a648c.spm"),
        direction("en", "te", 17141051, "a3fee2fcd39df975da28666c536adff60147dce59062fca6097bb42fb2a52500", "ed071e54-c2ea-4f38-bbcc-1d6908c50b78.bin",
            1056424, "41d0828d103a07e0608c604102ba4418fcb06e82b3742c1abc6d3ec343673e93", "2856b6b5-b3ef-4032-b2b3-f8923450de91.spm"),
        direction("en", "kn", 17141051, "17a5ddc86e24f62c04aa15272930275812b5c1674bec50a877528680d5834d2d", "5f0a491a-4a14-4591-b1a6-0a442f4e5ad5.bin",
            1065180, "1d41f1f6b67a8c29fa3aabbc7758b766bdd9acdbeec7d1277ab60c8e492c8b7a", "5999f7f2-21e7-439e-bf95-f8a1926ea499.spm"),
        direction("en", "ml", 17141051, "c461749c8315f6417104cf4df32e5063e86cb101203f9629512294c1c8ab5337", "061d2693-671d-448f-87a7-7fe7c2332180.bin",
            1109000, "8282614894087e4ffab325cbdb3aeeba35677f770ef8f253c189b392fe1f4d52", "8bd87d61-2179-402f-b6c4-314a3e750812.spm"),
        direction("en", "ur", 31561787, "0c29a5776a42ccb68f7969f41e64c0cd7a16ff00a5bfed0ed2809039febc202e", "20260824134606--396ed26c-84a7-470d-92d3-88c3bcd03788--887c2b23-bac9-49e1-8904-ddfd223aee5f.bin",
            842549, "24be4dacbcb080e4dba5cd025fbb90113de346dcb49930520f49fed484ac2d1f", "20260824134608--9800133e-bfe1-42b7-95ad-b1f0cc530aab--d059795e-dfed-4528-af77-637e840e9a67.spm"),
        direction("en", "ar", 31561787, "ae659d7045fc2e5d6ba50583586a5d94ee4358d92c019847e37b57a0e627faa8", "e282aa49-a77e-466e-b1b7-f98f34a9ea58.bin",
            863591, "8d93c54aa5e2044c416ec680b5ff9af0227bd698521666e8b1a1ea1b041fbae8", "793d9667-7929-4375-855d-96bbed2f113d.spm"),
        direction("en", "az", 31561787, "fcf1f5f36dd586db7078e938252f17ecb90ae6f2d1b28952fc3878738f81336a", "20261006203228--b54a8f81-7b8b-4a46-81e9-2bc40528020b--492ed9b0-dbe4-4a20-a6c9-96c5a6392606.bin",
            840767, "ebe0ebd2e652a03e2f23c2209b8c297930df2c5da9391c4afe7762ec04af899a", "20261006203230--297335ec-ee05-42bf-bdfd-8fff8b151da7--d0b3d6a9-ef61-4bdc-a0fe-8bfa18068476.spm"),
        direction("en", "cs", 31561787, "1d7855f91c3e2b8ef79fbea62707d46ceb8a1ad01834ef6dd500f32a7006cc2c", "6dc79644-4994-4816-8d12-418b11df69ff.bin",
            815154, "ee4b8ce15c8e1237c5f7a2d04741341beb0a5d5c09820f7ec08f13ee2b212755", "008ef5e3-4ba0-4d97-9dd6-5898c7348e28.spm"),
        direction("en", "fr", 31561787, "6322e296d4fecfe395a8d5723da4ec37ecbe6d7613bb1dfcf4b28e2a47498b68", "e0d7f3ee-163a-4b0a-8e44-8b208b39477d.bin",
            814404, "783abf3abe075afdf8d85d233994bef2c3a064e935ab1bed946820aff6ac002a", "c7c1bcf3-71f6-425a-a6ed-403bd9a0a759.spm"),
        direction("en", "de", 31561787, "8df29d9494d19f47fd5d97c6a73474c6f657e9f81c1a607c431d02befdf3810f", "23db71e7-b6d9-45eb-a47d-0290d7d8ef63.bin",
            810073, "69f730becafa48e3bb2c244eab66456877c08959a02f2bd5519b5a3088b62f9c", "261225ea-5a52-455b-981c-7d09c6e6da3c.spm"),
        direction("en", "id", 17141051, "f81f13eef703a4e0650ffc3138a0f4bab7b6c8bfd173ef1b7bda68d16b8bc7e8", "0d494914-73de-49af-804a-a4bd443f0554.bin",
            773211, "61bc7db24d3b6de638a02a280580a273fe0c942ecbe8a8204b2f81978211db22", "6c49d51b-167b-4bdc-aab8-2abe32105529.spm"),
        direction("en", "it", 31561787, "248f47568788ecc351da7e5e07064d4153b4f71e011364ae2c931ffeec4d1cc2", "29ae0d70-5e37-49e8-8da6-3e2c58da61d1.bin",
            812724, "3ef0211d4ae6db21440892f180f2019fe2bfc110a330ffa9d2eca9665e4f2bc5", "d9d5ffa9-b919-4491-9ab6-3dec34459768.spm"),
        direction("en", "ms", 17141051, "3d6961462ffa711413d513624d7e6399b3560c2b0994daa73b0a45699e657af8", "c389f1da-0c97-47d5-adc3-6ceaa0c4af07.bin",
            802440, "c1f182330fb8c80778da36dd6e5bde59464db2390f623ea62817081cc759695a", "136a7b29-aea9-483d-b96d-2683a55ecdb3.spm"),
        direction("en", "fa", 17141051, "456ad3952bcc59d208c76baba4dcef340ee4239416bd760d6fec27f9a16228f8", "8e412aee-68b4-46cd-aa00-1e7357db24c1.bin",
            843133, "6435d3d9d766159fe192ab90892540b438ad7adb7ab4ea4049f68d0b4cdea3bd", "203a10f4-6885-49c2-89e3-e7a4f3e3e738.spm"),
        direction("en", "pl", 31561787, "b0b59716bcc8f46b8dc6ab5c32a2732acaad42a5a6d9ae9b472526a1bb0d71d4", "640bd7ef-a977-417f-903c-00b5217cb7de.bin",
            821612, "2000f182efa8ce5f69bc3f9e574666b5bc2c0af684eedd32f69d15aa9021ea85", "dd8a3019-bd2f-405e-b95d-0cce7a29be2d.spm"),
        direction("en", "pt", 31561787, "07892fd2544ee79dcb643615d8f2debb9793fae16842e87c328e27a3dd26a770", "357d1004-e004-4f93-bbb5-b6b90641e9b4.bin",
            816726, "d9f46182823d5bbc84201252b2dfcac28f63e561f0ec827ed858f241864c9def", "e5688e52-a5c1-458b-9dbb-459fdcec0b7d.spm"),
        direction("en", "sk", 31561787, "e33af359fd58c8958104b1b74b3ea302800ccba2f125c1629e09d7f9dd9a3804", "12877c48-8898-4f14-bae8-ef4cf35a54c8.bin",
            808888, "cfa6a9e601d74686b117f041eb1ad9de94c34219110b67367d570a9e27026a46", "eabd7f47-1ca3-45a4-b04d-45b9a3e05ec0.spm"),
        direction("en", "es", 31561787, "3b1c399511c01c84c36fae5c0524df44096288efdc8236e182b5c97d7ad2244c", "a4ba0e94-16de-4058-9a44-5bbbbb3c8640.bin",
            816054, "5ae254fa9b15aa182e70fd2a6186b1333c63a29a48043a9224c6aa4fcac058ad", "170634fd-511a-4a28-b723-0a1025c67feb.spm"),
        direction("en", "tr", 17141051, "ea3cd4ee09de190df265c78d84260e277a9a8a3ddff05eb55d72afe7fc0fdbf4", "f48948a5-06b1-465b-a0dc-ea1a1a52323d.bin",
            798793, "a220363d60391f7ce3df8ec9785424dbc00c24d5786d1a4308cf8ca3ed3385c2", "462a6fc1-0f2d-4b61-ae3f-147bd9f9d588.spm"),
        direction("en", "uk", 31561787, "ed8bb4a811e1c45a259e91052080d25e5c8b4e2df0e59cb1521c04a57855ef97", "6c69578a-1f77-44ce-993d-4d37c81e081e.bin",
            922077, "4dd6a91feff71e745395dcc0d52f885848ca0d843d5f70628ca51b3be1b70b45", "ffea5811-fcfe-486e-8812-6284bd33ee3a.spm"),
    )
    private val byId = directions.associateBy { it.id }
    val packs = directions.flatMap { listOf(it.model, it.vocabulary) }

    private const val SOURCE = "https://firefox-settings-attachments.cdn.mozilla.net/main-workspace/translations-models"
    private fun direction(from: String, to: String, bytes: Long, sha256: String, at: String, vocabularyBytes: Long, vocabularySha256: String, vocabularyAt: String) = Direction(
        from, to,
        Pack("translate-$from$to", bytes, sha256, "$SOURCE/$at", false),
        Pack("words-$from$to", vocabularyBytes, vocabularySha256, "$SOURCE/$vocabularyAt", false),
    )
}
