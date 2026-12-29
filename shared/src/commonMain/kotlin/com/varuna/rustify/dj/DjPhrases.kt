package com.varuna.rustify.dj

import com.varuna.rustify.platform.defaultLanguage

/**
 * What the DJ says and writes, in each language of the interface. A table rather than resources: the
 * voice has its own language, which need not be the app's. `%s` is where the mood, artist or request goes.
 */
object DjPhrases {

    internal class Words(
        /** [DjMood] id → how the voice names it, after "let's start with" and "now". */
        val moods: Map<String, String>,
        val start: String,
        val change: String,
        val preview: String,
        val moreOf: String,
        /** [HeuristicDjProvider]'s vibe → what it says it is putting on. */
        val vibes: Map<String, String>,
        val discovery: String,
        val familiar: String,
        val looking: String,
        val keepGoing: String,
        val yourStyle: String,
        val welcome: String,
        val modelDownloading: String,
        val noModelOnPhone: String,
        val noLocalModel: String,
    )

    private fun moods(chill: String, energetic: String, happy: String, focus: String, melancholic: String) =
        mapOf("chill" to chill, "energetic" to energetic, "happy" to happy, "focus" to focus, "melancholic" to melancholic)

    private fun vibes(focus: String, workout: String, chill: String, party: String, sad: String, happy: String) =
        mapOf("focus" to focus, "workout" to workout, "chill" to chill, "party" to party, "sad" to sad, "happy" to happy)

    private val WORDS: Map<String, Words> = mapOf(
        "en" to Words(
            moods("something chill", "something energetic", "some feel-good vibes", "something to focus", "something more melancholic"),
            start = "Here's your DJ. Let's start with %s.",
            change = "Switching it up: now %s.",
            preview = "Hi, this is a test of my voice. How do I sound?",
            moreOf = "Playing more %s",
            vibes("Something to focus to", "Workout mode", "Slowing things down", "Turning up the energy", "Going a bit more melancholic", "Bringing the good vibes"),
            discovery = "Digging up something new for you",
            familiar = "Back to what you already love",
            looking = "Finding music for “%s”",
            keepGoing = "Keeping the vibe of what's playing",
            yourStyle = "Putting together a set in your style",
            welcome = "Here's your DJ. Let's spin a selection for you.",
            modelDownloading = "the on-device model is downloading",
            noModelOnPhone = "this phone has no on-device AI",
            noLocalModel = "no local model is running",
        ),
        "es" to Words(
            moods("algo tranquilo", "algo con energía", "buen rollo", "algo para concentrarte", "algo más melancólico"),
            start = "Aquí tu DJ. Empezamos con %s.",
            change = "Cambiamos de rollo: ahora %s.",
            preview = "Hola, esta es una prueba de mi voz. ¿Cómo sueno?",
            moreOf = "Poniendo más de %s",
            vibes("Algo para concentrarse", "A tope para entrenar", "Bajando el ritmo", "Subiendo la energía", "Poniendo algo más melancólico", "Poniendo buen rollo"),
            discovery = "Buscando cosas nuevas para ti",
            familiar = "Volviendo a lo que ya te gusta",
            looking = "Buscando música para «%s»",
            keepGoing = "Continuando el hilo de lo que suena",
            yourStyle = "Montando una sesión con tu estilo",
            welcome = "Aquí tu DJ. Vamos con una selección para ti.",
            modelDownloading = "el modelo del móvil se está descargando",
            noModelOnPhone = "este móvil no tiene IA en el dispositivo",
            noLocalModel = "no hay ningún modelo local en marcha",
        ),
        "ja" to Words(
            moods("落ち着いた曲", "元気な曲", "気分が上がる曲", "集中できる曲", "少し切ない曲"),
            start = "DJ です。まずは%sから始めましょう。",
            change = "雰囲気を変えて、次は%sです。",
            preview = "こんにちは、これは声のテストです。どう聞こえますか？",
            moreOf = "%s をもっと流します",
            vibes("集中できる曲を流します", "トレーニング向けの曲を流します", "ペースを落とします", "エネルギーを上げます", "少し切ない曲を流します", "明るい曲を流します"),
            discovery = "新しい曲を探しています",
            familiar = "お気に入りの曲に戻ります",
            looking = "「%s」に合う曲を探しています",
            keepGoing = "今の雰囲気のまま続けます",
            yourStyle = "あなた好みのセットを組んでいます",
            welcome = "DJ です。あなたのために選んだ曲をお届けします。",
            modelDownloading = "端末上のモデルをダウンロード中です",
            noModelOnPhone = "この端末には端末上の AI がありません",
            noLocalModel = "ローカルモデルが動いていません",
        ),
        "pt" to Words(
            moods("algo tranquilo", "algo com energia", "um som alto-astral", "algo para se concentrar", "algo mais melancólico"),
            start = "Aqui é o seu DJ. Vamos começar com %s.",
            change = "Mudando o clima: agora, %s.",
            preview = "Olá, este é um teste da minha voz. Como estou soando?",
            moreOf = "Tocando mais de %s",
            vibes("Algo para se concentrar", "Modo treino", "Diminuindo o ritmo", "Aumentando a energia", "Tocando algo mais melancólico", "Tocando um som alto-astral"),
            discovery = "Procurando novidades para você",
            familiar = "De volta ao que você já curte",
            looking = "Procurando música para “%s”",
            keepGoing = "Mantendo o clima do que está tocando",
            yourStyle = "Montando uma sessão com o seu estilo",
            welcome = "Aqui é o seu DJ. Vamos com uma seleção para você.",
            modelDownloading = "o modelo do celular está sendo baixado",
            noModelOnPhone = "este celular não tem IA no dispositivo",
            noLocalModel = "nenhum modelo local está em execução",
        ),
        "fr" to Words(
            moods("quelque chose de calme", "quelque chose d'énergique", "de la bonne humeur", "de quoi se concentrer", "quelque chose de plus mélancolique"),
            start = "Ici votre DJ. On commence avec %s.",
            change = "On change d'ambiance : maintenant, %s.",
            preview = "Bonjour, ceci est un test de ma voix. Qu'en pensez-vous ?",
            moreOf = "Encore plus de %s",
            vibes("De quoi se concentrer", "Mode entraînement", "On ralentit le rythme", "On fait monter l'énergie", "Quelque chose de plus mélancolique", "De la bonne humeur"),
            discovery = "À la recherche de nouveautés pour vous",
            familiar = "Retour à ce que vous aimez déjà",
            looking = "Recherche de musique pour « %s »",
            keepGoing = "On garde l'ambiance du moment",
            yourStyle = "Préparation d'un set dans votre style",
            welcome = "Ici votre DJ. Voici une sélection pour vous.",
            modelDownloading = "le modèle du téléphone est en cours de téléchargement",
            noModelOnPhone = "ce téléphone n'a pas d'IA intégrée",
            noLocalModel = "aucun modèle local n'est en marche",
        ),
        "de" to Words(
            moods("etwas Ruhigem", "etwas mit Energie", "guter Laune", "etwas zum Konzentrieren", "etwas Melancholischerem"),
            start = "Hier ist dein DJ. Wir starten mit %s.",
            change = "Stimmungswechsel: Weiter geht es mit %s.",
            preview = "Hallo, das ist ein Test meiner Stimme. Wie klinge ich?",
            moreOf = "Mehr von %s",
            vibes("Etwas zum Konzentrieren", "Trainingsmodus", "Wir schalten einen Gang zurück", "Mehr Energie", "Etwas Melancholischeres", "Gute Laune"),
            discovery = "Ich suche etwas Neues für dich",
            familiar = "Zurück zu dem, was du schon magst",
            looking = "Ich suche Musik zu „%s“",
            keepGoing = "Wir bleiben bei der aktuellen Stimmung",
            yourStyle = "Ich stelle ein Set in deinem Stil zusammen",
            welcome = "Hier ist dein DJ mit einer Auswahl für dich.",
            modelDownloading = "das Modell auf dem Gerät wird heruntergeladen",
            noModelOnPhone = "dieses Handy hat keine KI auf dem Gerät",
            noLocalModel = "es läuft kein lokales Modell",
        ),
        "it" to Words(
            moods("qualcosa di tranquillo", "qualcosa di energico", "un po' di buonumore", "qualcosa per concentrarti", "qualcosa di più malinconico"),
            start = "Ecco il tuo DJ. Cominciamo con %s.",
            change = "Cambiamo atmosfera: adesso %s.",
            preview = "Ciao, questa è una prova della mia voce. Come suono?",
            moreOf = "Ancora %s",
            vibes("Qualcosa per concentrarsi", "Modalità allenamento", "Rallentiamo il ritmo", "Alziamo l'energia", "Qualcosa di più malinconico", "Un po' di buonumore"),
            discovery = "Cerco qualcosa di nuovo per te",
            familiar = "Torniamo a ciò che già ami",
            looking = "Cerco musica per “%s”",
            keepGoing = "Restiamo nell'atmosfera di adesso",
            yourStyle = "Preparo una sessione nel tuo stile",
            welcome = "Ecco il tuo DJ, con una selezione per te.",
            modelDownloading = "il modello sul telefono si sta scaricando",
            noModelOnPhone = "questo telefono non ha l'IA sul dispositivo",
            noLocalModel = "nessun modello locale è attivo",
        ),
        "ru" to Words(
            moods("что-нибудь спокойное", "что-нибудь энергичное", "музыка для хорошего настроения", "музыка для концентрации", "что-нибудь более меланхоличное"),
            start = "С вами ваш диджей. Для начала — %s.",
            change = "Меняем настроение. Теперь — %s.",
            preview = "Привет, это проверка моего голоса. Как я звучу?",
            moreOf = "Включаю ещё: %s",
            vibes("Музыка для концентрации", "Режим тренировки", "Сбавляем темп", "Добавляем энергии", "Что-нибудь более меланхоличное", "Музыка для хорошего настроения"),
            discovery = "Ищу для вас что-то новое",
            familiar = "Возвращаемся к тому, что вы уже любите",
            looking = "Ищу музыку по запросу «%s»",
            keepGoing = "Продолжаем в том же настроении",
            yourStyle = "Собираю подборку в вашем стиле",
            welcome = "С вами ваш диджей. Вот подборка для вас.",
            modelDownloading = "модель на устройстве скачивается",
            noModelOnPhone = "на этом телефоне нет встроенного ИИ",
            noLocalModel = "локальная модель не запущена",
        ),
        "zh" to Words(
            moods("轻松的音乐", "有活力的音乐", "让人心情愉快的音乐", "适合专注的音乐", "更忧郁一点的音乐"),
            start = "我是你的 DJ。先来点%s。",
            change = "换个心情，接下来是%s。",
            preview = "你好，这是我的声音测试。听起来怎么样？",
            moreOf = "播放更多 %s",
            vibes("来点适合专注的音乐", "健身模式", "放慢节奏", "提升能量", "来点更忧郁的音乐", "来点愉快的音乐"),
            discovery = "正在为你寻找新音乐",
            familiar = "回到你喜欢的音乐",
            looking = "正在寻找与“%s”相关的音乐",
            keepGoing = "延续正在播放的氛围",
            yourStyle = "正在按你的风格编排",
            welcome = "我是你的 DJ。为你带来一组精选。",
            modelDownloading = "设备端模型正在下载",
            noModelOnPhone = "这部手机没有设备端 AI",
            noLocalModel = "没有运行中的本地模型",
        ),
        "pl" to Words(
            moods("coś spokojnego", "coś energicznego", "coś na dobry humor", "coś do skupienia", "coś bardziej melancholijnego"),
            start = "Tu twój DJ. Na początek %s.",
            change = "Zmieniamy klimat: teraz %s.",
            preview = "Cześć, to próba mojego głosu. Jak brzmię?",
            moreOf = "Gram więcej: %s",
            vibes("Coś do skupienia", "Tryb treningowy", "Zwalniamy tempo", "Podkręcamy energię", "Coś bardziej melancholijnego", "Coś na dobry humor"),
            discovery = "Szukam dla ciebie czegoś nowego",
            familiar = "Wracamy do tego, co już lubisz",
            looking = "Szukam muzyki dla „%s”",
            keepGoing = "Trzymamy klimat tego, co gra",
            yourStyle = "Układam set w twoim stylu",
            welcome = "Tu twój DJ. Oto wybór dla ciebie.",
            modelDownloading = "model na urządzeniu się pobiera",
            noModelOnPhone = "ten telefon nie ma AI na urządzeniu",
            noLocalModel = "nie działa żaden model lokalny",
        ),
        "tr" to Words(
            moods("sakin bir şeyler", "enerjik bir şeyler", "keyifli bir hava", "odaklanmak için bir şeyler", "daha melankolik bir şeyler"),
            start = "DJ’in burada. Başlangıç için %s.",
            change = "Havayı değiştiriyoruz: şimdi %s.",
            preview = "Merhaba, bu sesimin bir denemesi. Nasıl duyuluyorum?",
            moreOf = "Daha çok %s çalıyor",
            vibes("Odaklanmak için bir şeyler", "Antrenman kipi", "Tempoyu düşürüyoruz", "Enerjiyi yükseltiyoruz", "Biraz daha melankolik", "Keyifli bir hava"),
            discovery = "Senin için yeni bir şeyler arıyorum",
            familiar = "Zaten sevdiklerine dönüyoruz",
            looking = "“%s” için müzik arıyorum",
            keepGoing = "Çalanın havasını sürdürüyoruz",
            yourStyle = "Senin tarzında bir set hazırlıyorum",
            welcome = "DJ’in burada. İşte senin için bir seçki.",
            modelDownloading = "cihazdaki model indiriliyor",
            noModelOnPhone = "bu telefonda cihaz içi yapay zekâ yok",
            noLocalModel = "çalışan yerel model yok",
        ),
        "id" to Words(
            moods("sesuatu yang santai", "sesuatu yang energik", "suasana yang ceria", "sesuatu untuk fokus", "sesuatu yang lebih melankolis"),
            start = "Ini DJ-mu. Kita mulai dengan %s.",
            change = "Ganti suasana: sekarang %s.",
            preview = "Halo, ini tes suaraku. Bagaimana kedengarannya?",
            moreOf = "Memutar lebih banyak %s",
            vibes("Sesuatu untuk fokus", "Mode olahraga", "Melambatkan tempo", "Menaikkan energi", "Sedikit lebih melankolis", "Membawa suasana ceria"),
            discovery = "Mencari sesuatu yang baru untukmu",
            familiar = "Kembali ke yang sudah kamu suka",
            looking = "Mencari musik untuk “%s”",
            keepGoing = "Menjaga suasana yang sedang diputar",
            yourStyle = "Menyusun set dengan gayamu",
            welcome = "Ini DJ-mu. Inilah pilihan untukmu.",
            modelDownloading = "model di perangkat sedang diunduh",
            noModelOnPhone = "ponsel ini tidak punya AI di perangkat",
            noLocalModel = "tidak ada model lokal yang berjalan",
        ),
    )

    /** The languages the DJ has phrases in, as two-letter codes. */
    val languages: List<String> = WORDS.keys.toList()

    /** The words for [language] ("pt", "pt-BR"; blank: the system's), English when there are none. */
    internal fun words(language: String): Words =
        WORDS[language.ifBlank { defaultLanguage() }.lowercase().take(2)] ?: WORDS.getValue("en")

    /** Why the DJ is on the heuristic, for its intro. */
    fun modelDownloading(language: String): String = words(language).modelDownloading
    fun noModelOnPhone(language: String): String = words(language).noModelOnPhone
    fun noLocalModel(language: String): String = words(language).noLocalModel

    /** Full DJ announcement phrase for [moodId]; [first] = session start vs transition. */
    fun announce(voiceLang: String, moodId: String, first: Boolean): String {
        val w = words(voiceLang)
        return (if (first) w.start else w.change).replace("%s", w.moods[moodId] ?: moodId)
    }

    /** Short test phrase for previewing a voice (in the voice language). */
    fun previewPhrase(voiceLang: String): String = words(voiceLang).preview
}
