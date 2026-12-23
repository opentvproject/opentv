/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** What counts as sport, from a guide's own words. */
class SportsDetectorTest {

    private fun sportOf(category: String?, title: String = "Northport - Southbay"): Sport? =
        SportsDetector.spot(category, title)?.sport

    private fun expectCategories(sport: Sport, vararg categories: String) {
        for (category in categories) assertWithMessage(category).that(sportOf(category)).isEqualTo(sport)
    }

    private fun expectTitles(sport: Sport, vararg titles: String) {
        for (title in titles) assertWithMessage(title).that(sportOf(null, title)).isEqualTo(sport)
    }

    private fun expectNothing(vararg titles: String) {
        for (title in titles) assertWithMessage(title).that(SportsDetector.spot(null, title)).isNull()
    }

    // ---- Categories -----------------------------------------------------------------------------

    @Test
    fun `a category that says sport in any of many languages is enough`() {
        expectCategories(
            Sport.OTHER,
            "Sport", "Sports", "SPORT", "sport ", "Sports event", "Live Sports", "Sport/Freizeit", "Sportsendung",
            "Sportprogramm",
            "Deporte", "Deportes", "DEPORTIVO", "Programa deportivo", "Desporto", "Esporte", "Esportes", "Sport en direct",
            "Sportowe", "Sportovní", "Sporturi", "Urheilu", "Idrott", "Spor", "Íþróttir", "Thể thao", "Olahraga",
            "Спорт", "Спортивные", "Спортивная передача", "Αθλητικά", "Αθλητικη εκπομπη", "رياضة", "برامج رياضية",
            "الرياضة",
            "ספורט", "खेल", "খেলা", "体育", "體育", "スポーツ", "스포츠", "กีฬา",
        )
    }

    @Test
    fun `a category can name the sport itself`() {
        expectCategories(Sport.FOOTBALL, "Football", "Soccer", "Fußball", "FUSSBALL", "Fútbol", "Futbol", "Futebol", "Calcio", "Voetbal",
            "Fotboll", "Piłka nożna", "Sport/Football", "Sports: Soccer", "Футбол", "Ποδόσφαιρο", "كرة القدم", "כדורגל",
            "足球", "サッカー", "축구")
        expectCategories(Sport.TENNIS, "Tennis", "Tenis", "Теннис", "Τένις", "テニス")
        expectCategories(Sport.MOTORSPORT, "Motorsport", "Motor sport", "Motor racing", "Automovilismo", "Sport automobile", "Автоспорт")
        expectCategories(Sport.BASKETBALL, "Basketball", "Baloncesto", "Koszykówka", "Basket", "Баскетбол")
        expectCategories(Sport.CRICKET, "Cricket", "क्रिकेट")
        expectCategories(Sport.RUGBY, "Rugby", "Rugby Union", "Регби")
        expectCategories(Sport.GOLF, "Golf", "Гольф")
        expectCategories(Sport.COMBAT, "Boxing", "Boxeo", "Boxe", "Boxen", "Бокс", "Combat sports", "Kampfsport", "MMA")
        expectCategories(Sport.HOCKEY, "Ice Hockey", "Eishockey", "Хоккей", "Hokej")
        expectCategories(Sport.WINTER, "Winter sports", "Wintersport", "Ski", "Biathlon", "Sports d'hiver")
        expectCategories(Sport.CYCLING, "Cycling", "Cyclisme", "Radsport", "Ciclismo")
        expectCategories(Sport.WATER, "Swimming", "Voile", "Vela", "Natation", "Water sports")
        expectCategories(Sport.HORSES, "Horse racing", "Turf", "Equitation", "Pferdesport")
        expectCategories(Sport.DARTS, "Darts")
        expectCategories(Sport.SNOOKER, "Snooker", "Billard")
        expectCategories(Sport.HANDBALL, "Handball", "Balonmano", "Гандбол")
        expectCategories(Sport.VOLLEYBALL, "Volleyball", "Siatkówka", "Voleibol")
        expectCategories(Sport.ATHLETICS, "Athletics", "Leichtathletik", "Athlétisme", "Atletismo")
        expectCategories(Sport.AMERICAN_FOOTBALL, "American Football", "Fútbol americano", "NFL")
        expectCategories(Sport.OTHER, "Table tennis", "Tischtennis", "Badminton", "Gymnastics")
    }

    @Test
    fun `digital television's own genres are understood`() {
        expectCategories(Sport.OTHER, "Sports", "Sports magazines", "Team sports (excluding football)", "Mannschaftssport (außer Fußball)",
            "Sports d'équipe (hors football)", "Deportes de equipo (excepto fútbol)")
        expectCategories(Sport.FOOTBALL, "Football/Soccer")
        expectCategories(Sport.TENNIS, "Tennis/Squash")
        expectCategories(Sport.ATHLETICS, "Athletics")
        expectCategories(Sport.MOTORSPORT, "Motor sport")
        expectCategories(Sport.WATER, "Water sport")
        expectCategories(Sport.WINTER, "Winter sports")
        expectCategories(Sport.HORSES, "Equestrian")
        expectCategories(Sport.COMBAT, "Martial sports")
        // The Olympics and a coronation are both of these.
        assertThat(sportOf("Special events", "Winter Olympics 2030")).isEqualTo(Sport.OTHER)
        assertThat(sportOf("Special events", "The Coronation")).isNull()
        assertThat(SportsDetector.spot("Sports magazines", "The Round-up")!!.repeat).isTrue()
    }

    @Test
    fun `a category that only looks like sport is not`() {
        for (category in listOf(
            "Transport", "Public transport", "Passport", "Транспорт", "Movie", "Film", "Sports drama", "Sports film",
            "Sportfilm",
            "Movie/Sports", "Comedy", "News", "News/Sport", "Nachrichten/Sport", "Новости, спорт, погода",
            "Weather and sport",
            "Box Office", "Sci-Fi", "Cooking", "Food", "Kids", "Documentary", "Music", "Drama", "Фильм", "Кино",
            "Series", "Spa",
            "Sporadic", "Voiles", "Reality", "Current affairs", "Science", "Magazine", "Animation", "Sport anime",
        )) {
            assertWithMessage(category).that(sportOf(category, "Live Football: Northport v Southbay")).isNull()
        }
    }

    @Test
    fun `a category that says nothing leaves it to the title`() {
        for (category in listOf(null, "", " ", "Undefined", "N/A", "Other", "Sonstiges", "General", "-", "Programme")) {
            assertWithMessage("$category").that(sportOf(category, "Live Football: Northport v Southbay")).isEqualTo(Sport.FOOTBALL)
            assertWithMessage("$category").that(sportOf(category, "Kramer vs. Kramer")).isNull()
        }
    }

    @Test
    fun `where the category only says sport the title names it`() {
        assertThat(sportOf("Sport", "Live Football: Northport v Southbay")).isEqualTo(Sport.FOOTBALL)
        assertThat(sportOf("Sport", "UFC 301: Rivera v Stone")).isEqualTo(Sport.COMBAT)
        assertThat(sportOf("Sport", "Formel 1: Großer Preis von Monaco")).isEqualTo(Sport.MOTORSPORT)
        assertThat(sportOf("Sport", "Bundesliga: Köln - Bremen")).isEqualTo(Sport.FOOTBALL)
        assertThat(sportOf("Sport", "Handball-Bundesliga: Kiel - Flensburg")).isEqualTo(Sport.HANDBALL)
        assertThat(sportOf("Sports", "Premier League Darts")).isEqualTo(Sport.DARTS)
        assertThat(sportOf("Sports", "Table Tennis: World Cup")).isEqualTo(Sport.OTHER)
        assertThat(sportOf("Sports", "Sunday Social")).isEqualTo(Sport.OTHER)
        assertThat(sportOf("Sport", "Tenis stołowy: Superliga")).isEqualTo(Sport.OTHER)
        assertThat(sportOf("Спорт", "Чемпионат мира по хоккею")).isEqualTo(Sport.HOCKEY)
        assertThat(sportOf("Sport", "Mistrzostwa Świata w siatkówce")).isEqualTo(Sport.VOLLEYBALL)
    }

    @Test
    fun `football is another game where the title says so`() {
        assertThat(sportOf("Football", "NFL: Harbour City at Bay Town")).isEqualTo(Sport.AMERICAN_FOOTBALL)
        assertThat(sportOf("Football", "College Football: State v Tech")).isEqualTo(Sport.AMERICAN_FOOTBALL)
        assertThat(sportOf("Football", "AFL: Round 3")).isEqualTo(Sport.AUSTRALIAN_FOOTBALL)
        assertThat(sportOf("Football", "Northport v Southbay")).isEqualTo(Sport.FOOTBALL)
    }

    @Test
    fun `news about sport is kept but ranks with the repeats`() {
        assertThat(SportsDetector.spot("Sports news", "The Round-up")!!.repeat).isTrue()
        assertThat(SportsDetector.spot("Sport", "Sportschau")!!.repeat).isTrue()
        assertThat(SportsDetector.spot("Sport", "Northport v Southbay")!!.repeat).isFalse()
    }

    // ---- Titles, where there is no category -------------------------------------------------------

    @Test
    fun `a title that opens with the sport is enough`() {
        expectTitles(Sport.FOOTBALL, "Live Football: Northport v Southbay", "Football", "Fußball: Köln - Bremen", "Fútbol: Sevilla - Betis",
            "LIVE Soccer", "Futbol | Polonia - Niemcy", "Футбол. Спартак - Зенит", "Voetbal: Ajax - Feyenoord",
            "Football - Coupe de la Ligue",
            "[LIVE] Football, Northport - Southbay", "Calcio: Roma - Lazio", "كرة القدم: الأهلي - الزمالك",
            "サッカー 日本 vs 韓国", "足球：北京 - 上海")
        expectTitles(Sport.TENNIS, "Tennis: Shoreline Open Quarter-Final", "Live Tennis", "Tenis: Final", "Теннис. Уимблдон")
        expectTitles(Sport.RUGBY, "Rugby Union: Cape v Bay", "Rugby: Toulouse - Lyon")
        expectTitles(Sport.COMBAT, "Boxing: Title Fight Night", "Live Boxing: Rivera v Stone", "Boxeo de campeonato: en vivo")
        expectTitles(Sport.MOTORSPORT, "Motorsport: Coast Grand Prix")
        expectTitles(Sport.BASKETBALL, "Basketball: Gulls v Terns", "Koszykówka: Polska - Czechy")
        expectTitles(Sport.GOLF, "Golf: The Links Cup")
        expectTitles(Sport.DARTS, "Darts Masters", "Darts: World Championship")
        expectTitles(Sport.WINTER, "Biathlon: 10 km Sprint Herren", "Ski alpin : Slalom messieurs", "Skispringen Weltcup in Oslo")
        expectTitles(Sport.OTHER, "Badminton: All England Open", "Table Tennis: World Cup")
    }

    @Test
    fun `so is a competition that can't be anything else`() {
        expectTitles(Sport.FOOTBALL, "Premier League: Northport v Southbay", "UEFA Champions League", "Bundesliga, 12. Spieltag",
            "Ligue 1 : Lens - Lille", "La Liga: Sevilla - Betis", "Serie A: Roma - Lazio", "Copa del Rey",
            "MLS: Harbour at Bay",
            "Лига чемпионов. Реал - Бавария", "دوري أبطال أوروبا", "欧冠 皇马 vs 拜仁", "Euro 2028: Final",
            "Süper Lig: Galata - Fener")
        expectTitles(Sport.MOTORSPORT, "Formula 1: Monaco Grand Prix", "F1 Qualifying", "MotoGP: Gran Premio de Aragón", "Formel 1 - Das Rennen",
            "NASCAR Cup Series", "Dakar Rally Stage 4", "British Grand Prix")
        expectTitles(Sport.COMBAT, "UFC 301: Rivera v Stone", "UFC 301", "WWE Raw", "Cage Warriors 170")
        expectTitles(Sport.BASKETBALL, "NBA: Gulls @ Terns", "EuroLeague: Milano - Paris")
        expectTitles(Sport.CRICKET, "IPL 2027: Chennai v Mumbai", "T20 World Cup", "The Ashes: Day 4")
        expectTitles(Sport.RUGBY, "Six Nations: Wales v Ireland", "NRL Thursday Night")
        expectTitles(Sport.GOLF, "PGA Tour: The Coast Classic", "The Open: Round One", "Ryder Cup 2027")
        expectTitles(Sport.CYCLING, "Tour de France - étape 12", "Giro d'Italia", "Vuelta a España")
        expectTitles(Sport.AMERICAN_FOOTBALL, "NFL RedZone", "Super Bowl LXI")
        expectTitles(Sport.HOCKEY, "NHL: Bears at Kings", "КХЛ. СКА - ЦСКА")
        expectTitles(Sport.TENNIS, "Roland-Garros", "Australian Open: Day 3", "ATP 500 Hamburg")
        expectTitles(Sport.OTHER, "Winter Olympics 2026", "Jeux olympiques", "WM 2030: Kanada - Mexiko")
    }

    @Test
    fun `and two sides beside the talk of a competition`() {
        expectTitles(Sport.OTHER, "Cup Final: Northport v Southbay", "Northport vs Southbay - League Play-off", "Derby: Roma - Lazio",
            "Pokal: Kiel gegen Lemgo", "Кубок: Спартак - Зенит", "Copa: Sevilla x Betis")
        expectTitles(Sport.FOOTBALL, "Northport v Southbay (Football)", "Köln - Bremen, Fußball")
    }

    @Test
    fun `films shows and news are not sport`() {
        expectNothing(
            // Two sides, and nothing about any sport.
            "Kramer vs. Kramer", "Batman v Superman: Dawn of Justice", "Alien vs. Predator", "Freddy vs Jason",
            "Mac vs PC", "Godzilla x Kong",
            "Hunter x Hunter", "Spy x Family", "Justice League vs. Teen Titans", "Ford v Ferrari",
            "Scott Pilgrim vs. the World",
            "Roe v. Wade", "Joe Versus the Volcano", "MasterChef Final: Anna v Ben", "Rocky V",
            "Law & Order: The People v. Smith",
            // Words of sport in the name of something else.
            "La Liga de la Justicia", "La vuelta al mundo en 80 días", "Melodi Grand Prix", "Grand Prix der Volksmusik",
            "Grand Prix",
            "F1: The Movie", "F1", "Wimbledon", "World Series of Poker", "Boxing Day Special", "Sports Car Revival",
            "Karate Kid", "The Karate Kid Part II",
            "Bowling for Columbine", "Basket Case", "Swimming with Sharks", "Golf GTI: The Story",
            "The Final Countdown", "Friends Marathon",
            "Marathon Man", "Champions", "The Open Road", "The Masters of Horror", "Match Point",
            "The League of Extraordinary Gentlemen",
            "A League of Their Own", "The Match Factory", "Premier Inn: Behind the Doors", "Formula 51",
            "Open House: Smith v Jones",
            "Asterix aux Jeux olympiques", "Le meilleur pâtissier : championnat du monde", "El Grand Prix del verano",
            "Lego DC: Justice League vs. Bizarro League", "Rally Round the House", "Sports Night",
            "Swimming with Dolphins", "Ringen um die Macht",
            // Sport inside another word, or beside the news.
            "Passport to Paris", "Transport for London", "Transporter 3", "Sportsmanship and Other Stories",
            "News and Sport", "News, Sport and Weather",
            "BBC News: Sport and Weather", "Nachrichten, Sport und Wetter", "Segunda Guerra Mundial",
            "Новости. Спорт. Погода", "Транспорт будущего",
            // Everyday telly.
            "Cooking on the Quay", "Teil 3 - Das Finale", "Doctor Who", "Friends", "Tatort", "Match of the Kitchen",
            "Dance Cup",
            "Star Wars: Episode V - The Empire Strikes Back", "Rally Round the Flag, Boys!", "Turf", "Olympia", "Surf's Up",
        )
    }

    @Test
    fun `a dash alone makes no match of two halves of a title`() {
        expectNothing("Northport - Southbay", "Tatort - Der Fall", "Liga - Die Serie", "Cup Cakes - The Final Bake", "Championship Bakers - Part 2")
    }

    // ---- Repeats ----------------------------------------------------------------------------------

    @Test
    fun `repeats and highlights are told from the event itself`() {
        for (title in listOf(
            "Classic Matches", "Match of the Day", "Premier League Highlights", "Football Replay: Northport v Southbay",
            "Bundesliga (Wdh.)",
            "Tennis (R)", "Tennis [R]", "Formel 1: Zusammenfassung", "Fútbol: Resumen", "Rugby : temps forts",
            "Calcio: Sintesi",
            "Voetbal: samenvatting", "Футбол. Обзор тура", "Хоккей. Повтор", "ملخص مباراة", "Boxing Classics",
            "Snooker Highlights",
            "Bundesliga Wiederholung", "サッカー ハイライト", "Football Preview", "Tennis ᴿ",
        )) {
            assertWithMessage(title).that(SportsDetector.spot("Sport", title)!!.repeat).isTrue()
        }
        for (title in listOf(
            "Northport v Southbay", "Live Football: Northport v Southbay", "Tennis: Shoreline Open Quarter-Final",
            "Formel 1: Das Rennen",
            "Live: Grand Prix Sunday", "Boxing: Rivera v Stone", "Cricket: Wales v Ireland (W)",
            "Golf: The Coast Classic", "Rugby: Cape v Bay", "World Darts Championship", "UFC 301",
        )) {
            assertWithMessage(title).that(SportsDetector.spot("Sport", title)!!.repeat).isFalse()
        }
    }

    // ---- The sides ----------------------------------------------------------------------------------

    @Test
    fun `the same two sides are one subject however the title is dressed`() {
        fun subject(title: String) = SportsDetector.spot("Sport", title)!!.subject
        val match = subject("Northport v Southbay")
        for (title in listOf(
            "Live Football: Northport v Southbay", "Premier League: Northport vs Southbay",
            "Northport vs. Southbay (LIVE)", "NORTHPORT V SOUTHBAY",
            "Southbay v Northport", "Football: Northport - Southbay", "Northport – Southbay",
            "Live: Northport @ Southbay", "Northport x Southbay",
            "Live Northport v Southbay", "Northport × Southbay", "Northport V Southbay ᴸᶦᵛᵉ",
            "Premier League Northport v Southbay",
            "Northport v Southbay ᴺᵉʷ", "Football: Northport at Southbay",
        )) {
            assertWithMessage(title).that(subject(title)).isEqualTo(match)
        }
        assertThat(subject("Northport v Eastcliff")).isNotEqualTo(match)
        assertThat(subject("Malmö FF - Göteborg")).isEqualTo(subject("MALMO FF v GOTEBORG"))
    }

    @Test
    fun `a title that names no sides is its own words without the live`() {
        val one = SportsDetector.spot("Sport", "Live: Super Sunday")!!
        val other = SportsDetector.spot("Sport", "Super Sunday")!!
        assertThat(one.subject).isEqualTo(other.subject)
        assertThat(one.precision).isNotEqualTo(Precision.SIDES)
        assertThat(SportsDetector.spot("Sport", "Formel 1 - Das Rennen")!!.precision).isNotEqualTo(Precision.SIDES)
        assertThat(SportsDetector.spot("Sport", "Tennis - Day 3")!!.precision).isNotEqualTo(Precision.SIDES)
        assertThat(SportsDetector.spot("Sport", "Live at the Races")!!.precision).isNotEqualTo(Precision.SIDES)
        assertThat(SportsDetector.spot("Sport", "Boxing at Wembley")!!.precision).isNotEqualTo(Precision.SIDES)
        assertThat(SportsDetector.spot("Sport", "Northport v Southbay")!!.precision).isEqualTo(Precision.SIDES)
    }

    @Test
    fun `a title is told apart from one that any match could have`() {
        fun precision(title: String) = SportsDetector.spot("Sport", title)!!.precision
        for (title in listOf("UFC 301", "Formula 1: Monaco Grand Prix", "Golf: The Links Cup", "Tour de France: Stage 12, Lourdes", "Super Bowl Breakfast")) {
            assertWithMessage(title).that(precision(title)).isEqualTo(Precision.NAMED)
        }
        for (title in listOf(
            "Live Football", "Premier League", "Live: Premier League Football", "Bundesliga, 12. Spieltag",
            "Tennis - Day 3", "Super Sunday",
            "Wimbledon 2027: Day 5", "Sport", "Футбол", "サッカー", "La Liga 2", "World Darts Championship",
        )) {
            assertWithMessage(title).that(precision(title)).isEqualTo(Precision.VAGUE)
        }
    }

    @Test
    fun `the sides can come from the start of the description`() {
        val match = SportsDetector.spot("Sport", "Northport v Southbay")!!.subject
        for (about in listOf(
            "Northport v Southbay", "Northport v Southbay from the Harbour Stadium.",
            "Northport vs. Southbay (kick-off 8pm)",
            "Live: Northport v Southbay. Commentary by Sam Hill.", "Southbay gegen Northport aus dem Hafenstadion",
            "Premier League: Northport v Southbay",
        )) {
            assertWithMessage(about).that(SportsDetector.sidesIn(about)).isEqualTo(match)
        }
        for (about in listOf(
            "Highlights of the weekend's matches.", "Sam Hill looks back at Northport v Southbay.",
            "Who will win tonight? Northport v Southbay",
            "Action from the coast, as the two sides meet v old rivals", "", "v",
        )) {
            assertWithMessage(about).that(SportsDetector.sidesIn(about)).isNull()
        }
    }

    // ---- The lists themselves -------------------------------------------------------------------------

    @Test
    fun `no phrase is listed twice`() {
        val twice = Phrasebook.phrases.groupBy { it.words }.filterValues { it.size > 1 }
            .map { (words, entries) -> "${words.joinToString(" ")}: ${entries.map { "${it.clue} ${it.sport}" }}" }
        assertThat(twice).isEmpty()
    }

    @Test
    fun `the quick look lets every phrase about sport through`() {
        for (phrase in Phrasebook.phrases.filter { it.sport != null && it.clue != Clue.NAME_IN_CATEGORY }) {
            val text = phrase.words.joinToString(" ").replace("####", "2028").replace("#", "1")
            assertWithMessage(text).that(Phrasebook.mayHold(text)).isTrue()
        }
        assertThat(Phrasebook.mayHold("Cooking on the Quay")).isFalse()
        assertThat(Phrasebook.mayHold("Tatort")).isFalse()
    }
}
