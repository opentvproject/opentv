/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sports

/** What a phrase in a guide says about the airing it is found in. */
internal enum class Clue {
    /** What a sport is called. */
    NAME,

    /** Sport itself, without a word on which. */
    SPORT,

    /** What a sport is called, but an everyday word as well: trusted in a category only. */
    NAME_IN_CATEGORY,

    /** A competition that can be nothing else, wherever it stands in a title. */
    EVENT,

    /** A competition named with everyday words: it counts where it stands by itself ("La Liga: …"). */
    EVENT_ALONE,

    /** A programme about sport rather than sport itself. */
    SHOW,

    /** The talk of any competition: it takes a sport's name or two sides beside it. */
    HINT,

    /** What follows the name of a sport where it is meant as one: "Darts Masters", "Football Tonight". */
    FOLLOWS,

    /** "v", "gegen": what stands between two sides. */
    AGAINST,

    /** Said of what is shown as it happens. */
    LIVE,

    /** Said of what is not the event itself: repeats, highlights, magazines. */
    REPEAT,

    /** News, which often has sport in it without being about it. */
    NEWS,

    /** Reads like sport and is something else. */
    NOT_SPORT,

    /** Fiction, songs and shopping, whatever sport they are about. */
    RULES_OUT,
}

/**
 * The words the sports page goes by, as guides around the world write them.
 *
 * Accents and capitals don't matter (see [GuideWords]), so one spelling stands for all of them. `#` is
 * any number and `####` a year. A phrase is listed once; where one is part of another, the longer counts.
 */
internal object SportsWords {

    val NAMES: Map<Sport, String> = mapOf(
        Sport.FOOTBALL to """
            football, soccer, fußball, futbol, futebol, futsal, calcio, voetbal, fotboll, fotball, fodbold,
            jalkapallo, jalkapallon, jalgpall, fotbal, futbal, nogomet, fudbal, labdarúgás, foci, futboll, futbols,
            futbolas, piłka nożna, piłce nożnej, fotbale, futbale, nogometu, fudbalu, labdarúgó, futbolo, futbola,
            jalgpalli, футболу, футболі, ποδοσφαίρου, fótbolti, knattspyrna, bóng đá, sepak bola, sepakbola,
            bola sepak, ποδόσφαιρο, футбол, фудбал, كرة القدم, كرة قدم, فوتبال, כדורגל, फुटबॉल, ফুটবল, ฟุตบอล, บอลสด,
            足球, サッカー, 축구
        """,
        Sport.TENNIS to """
            tennis, tenis, tenisie, tenisu, teniso, tenisa, теннису, tenisas, teniss, quần vợt, τένις, теннис, теніс,
            тенис, تنس, التنس, טניס, เทนนิส, テニス, 网球, 網球, 테니스
        """,
        Sport.MOTORSPORT to """
            motorsport, motorsports, motor sport, motor sports, motor racing, auto racing, car racing,
            motorcycle racing, autosport, autosports, sport automobile, sports mécaniques, automovilismo,
            automobilismo, motociclismo, motocyclisme, motorsporty, sporty motorowe, sporty samochodowe, motosport,
            rally, rallye, rallying, speedway, żużel, motocross, supercross, karting, moottoriurheilu, motor sporları,
            motor yarışları, автоспорт, мотоспорт, автогонки, мотогонки, سباق السيارات, رياضة المحركات, モータースポーツ, 赛车,
            賽車, 모터스포츠
        """,
        Sport.BASKETBALL to """
            basketball, basket, baloncesto, básquet, básquetbol, basquete, basquetebol, pallacanestro, basketbal,
            koszykówka, koszykówce, basketbalu, košarci, krepšinio, basketbola, korvpalli, баскетболу, koripallo,
            koripallon, košarka, kosárlabda, baschet, basketbol, basketbols, korvpall, krepšinis, körfubolti, bóng rổ,
            bola basket, μπάσκετ, баскетбол, кошарка, كرة السلة, כדורסל, บาสเกตบอล, バスケ, 篮球, 籃球, 농구
        """,
        Sport.CRICKET to """
            cricket, kricket, крикет, क्रिकेट, ক্রিকেট, کرکٹ, கிரிக்கெட், క్రికెట్, クリケット, 板球, 크리켓
        """,
        Sport.RUGBY to """
            rugby, rugby union, rugby league, ragbi, ragby, ράγκμπι, регби, регбі, الرغبي, רוגבי, ラグビー, 橄榄球, 橄欖球, 럭비
        """,
        Sport.GOLF to """
            golf, γκολφ, гольф, голф, الجولف, الغولف, גולף, ゴルフ, 高尔夫, 高爾夫, 골프
        """,
        Sport.COMBAT to """
            boxing, boxen, boxe, boxeo, boksen, boks, boxning, boksing, boksning, nyrkkeily, ökölvívás, πυγμαχία,
            бокс, боксу, boksie, الملاكمة, ملاكمة, אגרוף, kickboxing, kick boxing, kickboxen, muay thai, mma,
            mixed martial arts, martial sports, combat sports, kampfsport, kampsport, vechtsport, sports de combat,
            deportes de combate, sport da combattimento, arts martiaux, arts martiaux mixtes, artes marciales mixtas,
            sztuki walki, sporty walki, единоборства, смешанные единоборства, judo, дзюдо, karate, taekwondo,
            jiu jitsu, wrestling, lucha libre, ringen, sumo, güreş, yağlı güreş, มวย, ボクシング, プロレス, 格闘技, 相撲, 大相撲, 拳击,
            拳擊, 권투, 격투기
        """,
        Sport.HOCKEY to """
            hockey, ice hockey, field hockey, eishockey, ijshockey, ishockey, hockey sur glace, hockey su ghiaccio,
            hockey sobre hielo, jääkiekko, jääkiekon, hokeju, hokeji, hokeja, хоккею, хокею, hokej, hokej na lodzie,
            hokej na ledu, lední hokej, jégkorong, hochei, buz hokeyi, jäähoki, hokejs, ledo ritulys, χόκεϊ, хоккей,
            хокей, хокеј, الهوكي, הוקי, アイスホッケー, 冰球, 아이스하키
        """,
        Sport.AMERICAN_FOOTBALL to """
            american football, gridiron, football américain, fútbol americano, futebol americano, football americano,
            amerikanischer football, amerikansk fotboll, amerikansk fotball, amerikansk fodbold, amerikaans voetbal,
            futbol amerykański, americký fotbal, amerikan futbolu, amerikai foci, американский футбол, アメリカンフットボール,
            アメフト, 美式足球, 美式橄榄球, 미식축구
        """,
        Sport.AUSTRALIAN_FOOTBALL to """
            australian football, australian rules, australian rules football, aussie rules
        """,
        Sport.BASEBALL to """
            baseball, béisbol, beisebol, baseboll, honkbal, бейсбол, 野球, 棒球, 야구
        """,
        Sport.HANDBALL to """
            handball, balonmano, handebol, andebol, pallamano, handbal, piłka ręczna, håndbold, handboll, käsipallo,
            käsipallon, kézilabda, piłce ręcznej, rukometu, házené, гандболу, гандболі, rukomet, rokomet, házená,
            hádzaná, hentbol, käsipall, handbols, handbolti, χάντμπολ, гандбол, ракомет, كرة اليد, כדוריד, ハンドボール, 手球,
            핸드볼
        """,
        Sport.VOLLEYBALL to """
            volleyball, beach volleyball, beachvolleyball, volley, beach volley, voleibol, vóley, vôlei, pallavolo,
            volleybal, siatkówka, siatkówce, odbojci, volejbalu, волейболу, lentopallo, lentopallon, odbojka,
            röplabda, voleybol, volejbal, võrkpall, volejbols, tinklinis, bóng chuyền, bola voli, βόλεϊ, βόλεϋ,
            волейбол, одбојка, الكرة الطائرة, כדורעף, วอลเลย์บอล, バレーボール, 排球, 배구
        """,
        Sport.CYCLING to """
            cycling, radsport, cyclisme, ciclismo, wielrennen, kolarstwo, cykling, cykelsport, cyklistika, sykling,
            pyöräily, kerékpározás, biciklizam, kolesarstvo, ciclism, bisiklet, ποδηλασία, велоспорт, велогонки, 自転車,
            自行车, 사이클
        """,
        Sport.ATHLETICS to """
            athletics, track and field, leichtathletik, athlétisme, atletismo, atletica, atletica leggera, atletiek,
            lekkoatletyka, lekkoatletyce, lekka atletyka, yleisurheilun, лёгкой атлетике, friidrott, friidrett,
            atletik, yleisurheilu, atletika, atletism, atletizm, kergejõustik, vieglatlētika, στίβος, лёгкая атлетика,
            легка атлетика, ألعاب القوى, אתלטיקה, 陸上, 田径, 田徑, 육상
        """,
        Sport.WINTER to """
            winter sports, winter sport, wintersport, vintersport, sports d'hiver, deportes de invierno,
            desportos de inverno, esportes de inverno, sport invernali, sporty zimowe, zimní sporty, zimski športi,
            zimski sportovi, téli sportok, sporturi de iarnă, kış sporları, talviurheilu, зимние виды спорта,
            зимові види спорту, skiing, alpine skiing, cross country skiing, freestyle skiing, ski, ski alpin,
            ski alpine, ski nordique, ski de fond, ski freestyle, ski jumping, skisport, skispringen, skifliegen,
            skifahren, skilanglauf, langlauf, nordische kombination, esquí, esquí alpino, esquí de fondo, sci alpino,
            sci di fondo, sci nordico, narciarstwo, narciarstwo alpejskie, skoki narciarskie, biegi narciarskie,
            lyžování, skoky na lyžích, lyžiarstvo, skijanje, smučanje, skidor, längdskidor, backhoppning, langrenn,
            skihopp, hiihto, maastohiihto, mäkihyppy, лыжи, лыжные гонки, лыжным гонкам, лыжный спорт,
            горнолыжный спорт, горные лыжи, прыжки с трамплина, biathlon, biatlon, biathlonie, biatlonu, биатлону,
            біатлону, ampumahiihto, ampumahiihdon, skidskytte, skiskyting, skiskydning, биатлон, біатлон, bobsleigh,
            bobsport, rodeln, luge, snowboard, snowboarding, curling, figure skating, speed skating, short track,
            eiskunstlauf, eisschnelllauf, patinage artistique, patinage de vitesse, patinaje artístico,
            patinagem artística, pattinaggio, łyżwiarstwo, schaatsen, skøyter, konståkning, taitoluistelu,
            фигурное катание, фигурному катанию, конькобежный спорт, スキー, フィギュアスケート, 滑雪, 花样滑冰, 피겨, 스키
        """,
        Sport.WATER to """
            water sports, water sport, watersport, watersports, wassersport, vattensport, sports nautiques,
            sports aquatiques, deportes acuáticos, deportes náuticos, sport acquatici, sporty wodne,
            водные виды спорта, swimming, schwimmen, natation, natación, natação, nuoto, zwemmen, pływanie, simning,
            svømning, svømming, uinti, úszás, plavání, plávanie, plivanje, înot, yüzme, плавание, плавання, السباحة,
            water polo, waterpolo, wasserball, pallanuoto, piłka wodna, vaterpolo, vízilabda, водное поло, sailing,
            segeln, segelsport, zeilen, żeglarstwo, парусный спорт, surfing, windsurfing, kitesurfing, rowing, rudern,
            aviron, roeien, wioślarstwo, canottaggio, гребля, canoeing, synchronised swimming, artistic swimming, 水泳,
            競泳, 游泳, 수영
        """,
        Sport.HORSES to """
            horse racing, horseracing, harness racing, horse sports, equestrian, equestrian sports, equestrianism,
            show jumping, showjumping, dressage, pferdesport, pferderennen, reitsport, reiten, springreiten,
            dressurreiten, trabrennen, galopprennen, hippisme, équitation, sports équestres, courses hippiques,
            hípica, hipismo, ippica, equitazione, carreras de caballos, paardensport, paardenrennen, jeździectwo,
            wyścigi konne, ridsport, hästsport, travsport, hestesport, hevosurheilu, lovassport, jezdectví, dostihy,
            at yarışı, at yarışları, binicilik, ιππασία, ιπποδρομίες, конный спорт, скачки, سباق الخيل, الفروسية,
            فروسية, 競馬, 赛马, 賽馬, 경마, 馬術
        """,
        Sport.DARTS to """
            darts, dart, βελάκια, дартс, ダーツ, 飞镖, 다트
        """,
        Sport.SNOOKER to """
            snooker, billiards, pool billiards, nine ball, billard, biliardo, billar, bilhar, biljart, biljard,
            bilard, bilardo, kulečník, biljar, снукер, бильярд, більярд, ビリヤード, 台球, 斯诺克, 당구
        """,
        Sport.OTHER to """
            gaelic football, gaelic games, hurling, camogie, shinty, table tennis, tischtennis, tennis de table,
            tenis de mesa, tennis da tavolo, tennistavolo, tafeltennis, bordtennis, pöytätennis, tenis stołowy,
            stolní tenis, stolný tenis, namizni tenis, asztalitenisz, tenis de masă, masa tenisi, lauatennis,
            настольный теннис, настільний теніс, 卓球, 乒乓球, 탁구, padel, badminton, squash, бадминтон, бадмінтон, バドミントン,
            羽毛球, 배드민턴, floorball, unihockey, innebandy, salibandy, florbal, bandy, korfball, korfbal, netball,
            lacrosse, softball, kabaddi, कबड्डी, lawn bowls, bowling, gymnastics, turnen, gymnastique, gimnasia,
            ginástica, ginnastica, gymnastiek, gimnastyka, voimistelu, гимнастика, гімнастика, 体操, 體操, 체조, triathlon,
            triatlon, триатлон, weightlifting, gewichtheben, haltérophilie, halterofilia, тяжёлая атлетика, strongman,
            crossfit, skateboarding, sport climbing, archery, escrime, esgrima, modern pentathlon, киберспорт,
            кіберспорт
        """,
    )

    const val SPORT = """
        sport, sports, esport, esports, e sport, e sports, deporte, deportes, deportivo, deportiva, deportivos,
        deportivas, desporto, desportos, desportivo, desportiva, esporte, esportes, esportivo, esportiva, spor,
        idrott, idrett, urheilu, íþróttir, kirolak, chwaraeon, thể thao, olahraga, sukan, michezo, спорт, спорту,
        αθλητικά, αθλητικό, αθλητική, αθλητικές, αθλητισμός, رياضة, رياضه, الرياضة, رياضي, رياضية, الرياضية, ورزش,
        ورزشی, کھیل, ספורט, הספורט, खेल, खेलकूद, খেলা, খেলাধুলা, விளையாட்டு, క్రీడలు, სპორტი, სპორტული, սպորտ, กีฬา,
        スポーツ, 体育, 體育, 运动, 運動, 스포츠, extremsport, funsport, ballsport, behindertensport, breitensport, mannschaftssport,
        teamsport, topsport, toppidrett
    """

    /** Beside a wood, a sail and a glass of something, these are sports too. */
    val NAMES_IN_CATEGORY: Map<Sport, String> = mapOf(
        Sport.WATER to "voile, vela, remo, surf",
        Sport.HORSES to "turf, horse, horses, horse riding, ravit, galopp, trav",
        Sport.CYCLING to "radfahren, kerékpár, sykkel",
        Sport.SNOOKER to "pool",
        Sport.OTHER to "racing, bowls, olympia, skating, fencing, climbing",
    )

    val EVENTS: Map<Sport, String> = mapOf(
        Sport.FOOTBALL to """
            premier league, champions league, europa league, conference league, nations league, women's super league,
            uefa, fifa, conmebol, afcon, euro ####, club world cup, concacaf, africa cup of nations, fa cup, efl,
            efl cup, efl championship, carabao cup, league one, league two, scottish premiership, scottish cup,
            community shield, laliga, la liga santander, la liga ea sports, segunda división, copa del rey,
            copa américa, copa libertadores, conmebol libertadores, copa sudamericana, conmebol sudamericana, liga mx,
            mls, saudi pro league, bundesliga, dfb pokal, serie a tim, serie a enilive, coppa italia,
            supercoppa italiana, ligue #, coupe de france, trophée des champions, coupe d'afrique des nations,
            eredivisie, knvb beker, jupiler pro league, primeira liga, liga portugal, taça de portugal, taça da liga,
            brasileirão, brasileirao série a, campeonato brasileiro, süper lig, ekstraklasa, liga mistrzów,
            liga europy, liga konferencji, liga narodów, allsvenskan, superettan, eliteserien, superligaen,
            veikkausliiga, superliga, liga de campeones, liga dos campeões, liga das nações, liga de naciones,
            ligue des champions, ligue europa, ligue des nations, şampiyonlar ligi, avrupa ligi, liga prvaka,
            liga mistrů, liga majstrov, liga campionilor, bajnokok ligája, mestarien liiga, night football,
            лига чемпионов, лига европы, лига конференций, лига наций, ліга чемпіонів, ліга європи, премьер лига, рпл,
            ла лига, бундеслига, серия а, суперлига, кубок россии, دوري أبطال, الدوري الإنجليزي, الدوري الإسباني,
            الدوري الإيطالي, الدوري السعودي, الدوري الألماني, الدوري الفرنسي, الدوري الأوروبي, دوري روشن, كأس العالم,
            كأس أمم, ליגת האלופות, ליגת העל, פרמייר ליג, チャンピオンズリーグ, プレミアリーグ, jリーグ, พรีเมียร์ลีก, 欧冠, 英超, 西甲, 德甲, 意甲,
            法甲, 中超, 챔피언스리그, 프리미어리그, k리그
        """,
        Sport.TENNIS to """
            wimbledon, roland garros, australian open, french open, atp, wta, davis cup, billie jean king cup,
            laver cup, us open tennis
        """,
        Sport.MOTORSPORT to """
            formula 1, formula 2, formula 3, formula 4, formula one, formula e, formel 1, formel 2, formel 3,
            formel eins, formule 1, formule 2, formule 3, формула 1, формула 2, f1, f2, f3, grand prix, gran premio,
            großer preis von, moto gp, motogp, moto2, moto3, superbike, superbikes, wsbk, wrc, fia wec, dtm, btcc,
            indycar, nascar, imsa, mxgp, gt world challenge, supercars championship, indy 500, daytona 500,
            isle of man tt, 24 hours of le mans, 24 heures du mans, 24h le mans, 24 stunden von le mans, le mans 24,
            24h nürburgring, dakar rally, rally dakar, rallye dakar, pge ekstraliga, гран при
        """,
        Sport.BASKETBALL to """
            nba, wnba, euroleague, turkish airlines euroleague, eurocup, acb, liga endesa, lega basket,
            college basketball, march madness, fiba, баскетбольная лига, нба
        """,
        Sport.CRICKET to """
            indian premier league, tata ipl, ipl ####, t20, t20 world cup, t20 blast, vitality blast, big bash,
            big bash league, test cricket, county championship, icc champions trophy, icc men's, icc women's,
            ranji trophy, sheffield shield, women's premier league
        """,
        Sport.RUGBY to """
            six nations, super rugby, premiership rugby, gallagher premiership, united rugby championship, nrl,
            state of origin, rugby world cup, investec champions cup, tri nations, autumn nations series,
            british and irish lions, pro d2
        """,
        Sport.GOLF to """
            pga, pga tour, lpga, ryder cup, solheim cup, presidents cup, masters tournament, the open championship,
            dp world tour, liv golf
        """,
        Sport.COMBAT to """
            ufc, wwe, aew, bellator, pfl, ksw, cage warriors, oktagon mma, glory kickboxing, wrestlemania, smackdown,
            monday night raw, tna wrestling, impact wrestling, top rank boxing, matchroom boxing
        """,
        Sport.HOCKEY to """
            nhl, khl, shl, iihf, stanley cup, champions hockey league, extraliga, hockeyallsvenskan, penny del, нхл,
            кхл
        """,
        Sport.AMERICAN_FOOTBALL to """
            nfl, cfl, xfl, super bowl, pro bowl, rose bowl, sugar bowl, orange bowl, cotton bowl, college football,
            high school football, нфл
        """,
        Sport.AUSTRALIAN_FOOTBALL to "afl, aflw",
        Sport.BASEBALL to "mlb, world series, npb, kbo, serie del caribe, プロ野球",
        Sport.HANDBALL to "ehf, liga asobal, asobal, starligue",
        Sport.VOLLEYBALL to "volleyball nations league, vnl, plusliga, superlega, cev champions league",
        Sport.CYCLING to """
            tour de france, giro d'italia, vuelta a españa, paris roubaix, milano sanremo, liège bastogne liège,
            tour of flanders, ronde van vlaanderen, tour de suisse, tour de romandie, critérium du dauphiné,
            tour of britain, tour de pologne, tirreno adriatico, strade bianche, amstel gold race, flèche wallonne,
            uci world tour, тур де франс
        """,
        Sport.ATHLETICS to """
            diamond league, world athletics, london marathon, berlin marathon, boston marathon,
            new york city marathon, chicago marathon
        """,
        Sport.WINTER to """
            vierschanzentournee, four hills tournament, hahnenkammrennen, ski world cup, skiweltcup, biathlon weltcup,
            fis world cup, fis alpine
        """,
        Sport.WATER to """
            america's cup, americas cup, vendée globe, the boat race, sailgp, world aquatics, the ocean race
        """,
        Sport.HORSES to """
            royal ascot, cheltenham festival, cheltenham gold cup, grand national, kentucky derby, epsom derby,
            melbourne cup, breeders cup, itv racing, prix de l'arc de triomphe, prix d'amérique,
            grand prix d'amérique, großer preis von aachen
        """,
        Sport.DARTS to "pdc, premier league darts, world matchplay, world grand prix darts",
        Sport.SNOOKER to "world snooker, championship league snooker, world grand prix snooker",
        Sport.OTHER to """
            olympics, olympic games, winter olympics, olympic winter games, olympische spiele,
            olympische winterspiele, olympische sommerspiele, jeux olympiques, juegos olímpicos, jogos olímpicos,
            giochi olimpici, olimpiadi, olympische spelen, igrzyska olimpijskie, olympiska spelen, olympiske leker,
            olympiske lege, olympialaiset, olympijské hry, olimpiai játékok, olimpijske igre, jocurile olimpice,
            olimpiyat oyunları, олимпийские игры, олимпиада, ολυμπιακοί αγώνες, الألعاب الأولمبية, האולימפיאדה,
            オリンピック, 奥运会, 奧運會, 올림픽, paralympics, paralympic games, commonwealth games, asian games, european games,
            pan american games, world games, invictus games, x games, universiade, world grand prix, us open,
            u s open, gaa, the sunday game, world cup, coupe du monde, copa del mundo, copa do mundo, coppa del mondo,
            weltcup, wereldbeker, puchar świata, cupa mondială, dünya kupası, παγκόσμιο κύπελλο, кубок мира, чм ####,
            wm ####, vm ####, مباراة
        """,
    )

    /** Any other words beside these and they are gentlemen, a tour of the world or a film about racing. */
    val EVENTS_ALONE: Map<Sport, String> = mapOf(
        Sport.FOOTBALL to "la liga, serie a, serie b, serie c, super sunday, premiership",
        Sport.RUGBY to "top 14",
        Sport.CRICKET to "the hundred, the ashes",
        Sport.GOLF to "the open",
        Sport.COMBAT to "one championship",
        Sport.HOCKEY to "national league",
        Sport.CYCLING to "la vuelta",
        Sport.OTHER to "super league, the masters, mundial, mundiales, mondiali, mondial",
    )

    val SHOWS: Map<Sport, String> = mapOf(
        Sport.FOOTBALL to "match of the day, football focus, soccer saturday, goals on sunday, téléfoot",
        Sport.MOTORSPORT to "f1 show, the f1 show",
        Sport.OTHER to """
            sports news, sport news, sports talk, sports magazine, sports documentary, sports review, sports tonight,
            sportscenter, sportschau, sportstudio, sportnachrichten, sportreportage, sportmagazin, sportdokumentation,
            sportdoku, sportnytt, sportnyheter, sportnieuws, noticias deportivas, notícias esportivas, studio sport,
            blickpunkt sport, eurosport news, domenica sportiva, stade 2, новости спорта, вести спорт, أخبار الرياضة
        """,
    )

    const val HINTS = """
        cup, copa, coppa, coupe, pokal, puchar, beker, pohár, kup, kupa, kupası, kubok, кубок, κύπελλο, league, liga,
        ligue, lig, ligi, лига, ліга, championship, championships, championnat, campeonato, campionato, campionati,
        campionat, meisterschaft, meisterschaften, weltmeisterschaft, europameisterschaft, világbajnokság, првенство,
        mistrzostwa, mistrovství, majstrovstvá, prvenstvo, mästerskap, mesterskab, mesterskap, şampiyonası, bajnokság,
        чемпионат, чемпіонат, πρωτάθλημα, first division, second division, match, partita, wedstrijd, utakmica, zápas,
        mecz, mérkőzés, ottelu, αγώνας, матч, qualifier, qualifiers, qualifying, qualification, qualifikation,
        clasificatorio, eliminatorias, playoff, playoffs, play off, play offs, плей офф, friendly, friendlies,
        freundschaftsspiel, testspiel, amistoso, amichevole, товарищеский матч, derby, derbi, дерби, clásico,
        tournament, turnier, torneo, torneio, tournoi, turnaj, turniej, турнир, trophy, trofeo, trophée, shield,
        matchday, spieltag, jornada, kolejka, round of 16, all ireland, test match, first test, second test,
        third test, fourth test, fifth test, odi, ipl, innings, ncaa, grand slam, title fight, fight night,
        heavyweight, middleweight, welterweight, lightweight, bantamweight, featherweight, flyweight, cruiserweight,
        kick off, kickoff
    """

    const val FOLLOWERS = """
        masters, open, series, tour, final, finals, finale, semi final, semi finals, quarter final, quarter finals,
        grand final, halbfinale, viertelfinale, achtelfinale, финал, wm, em, vm, from, aus, tonight, today, weekly,
        daily, extra, central, world, aktuell
    """

    /** A lone dash can stand between two sides as well, but also between anything else: see [sidesOf]. */
    const val AGAINST = "v, vs, versus, x, gegen, contre, contra, kontra, tegen, против, проти, ضد, נגד"

    const val LIVE = """
        live, direct, en direct, directo, en directo, en vivo, ao vivo, diretta, in diretta, canlı, canlı yayın,
        na żywo, naživo, živě, uživo, v živo, élő, suora, suorana, direkte, direkt, rechtstreeks, langsung, trực tiếp,
        ζωντανά, эфир, прямой эфир, в прямом эфире, прямая трансляция, مباشر, بث مباشر, ישיר, שידור חי, בשידור חי
    """

    const val REPEATS = """
        highlight, highlights, replay, replays, repeat, rerun, re run, encore, rewind, recap, review, preview,
        round up, roundup, classics, classic match, classic matches, classic games, classic fights, greatest games,
        greatest matches, archive, magazine, magazines, documentary, documentaries, talk, non event, zusammenfassung,
        wiederholung, wdh, whg, aufzeichnung, magazin, doku, dokumentation, vorschau, rückblick, rediffusion,
        temps forts, le résumé, résumé, différé, en différé, documentaire, resumen, repetición, redifusión,
        reposición, diferido, previa, documental, resumo, melhores momentos, replica, sintesi, differita,
        documentario, samenvatting, herhaling, powtórka, skrót, skróty, retransmisja, magazyn, sammandrag,
        höjdpunkter, repris, sammendrag, høydepunkter, højdepunkter, genudsendelse, reprise, kooste, uusinta,
        összefoglaló, ismétlés, sestřih, opakování, záznam, zostrih, opakovanie, sažetak, repriza, snimka, povzetek,
        ponovitev, rezumat, reluare, özet, tekrar, στιγμιότυπα, επανάληψη, обзор, повтор, в записи, лучшее, журнал,
        огляд, ملخص, إعادة, שידור חוזר, תקציר, cuplikan, siaran ulang, 録画, 再放送, ハイライト, 重播, 集锦, 재방송, 하이라이트
    """

    const val NEWS = """
        news, nachrichten, noticias, nouvelles, actualités, informations, notizie, telegiornale, nieuws, nyheter,
        nyheder, uutiset, wiadomości, zprávy, správy, vijesti, vesti, hírek, știri, haber, haberler, weather, wetter,
        météo, новости, новини, вести, ειδήσεις, أخبار, الأخبار, חדשות, ニュース, 新闻, 新聞, 뉴스
    """

    const val NOT_SPORT = """
        boxing day, grand prix del verano, gran premio del verano, melodi grand prix, grand prix eurovision,
        eurovision grand prix, world series of poker, best of #, justice league, liga de la justicia,
        la liga de la justicia, liga da justiça, ligue des justiciers, лига справедливости, liga sprawiedliwości,
        league of extraordinary gentlemen, a league of their own, league of legends, sports car, sports cars,
        golf gti, vw golf, volkswagen golf, table football, box office, match game, karate kid, formula milk
    """

    const val RULED_OUT = """
        movie, movies, film, films, filme, filmy, feature film, spielfilm, fernsehfilm, película, películas, cinema,
        cine, kino, drama, dramas, drame, comedy, comedies, comédie, comedia, komödie, komedie, komedia, sitcom, soap,
        telenovela, cartoon, cartoons, animation, animated, anime, dessin animé, zeichentrick, fiction, horror,
        thriller, romance, biopic, фильм, фильмы, кино, сериал, мультфильм, комедия, драма, dizi, فيلم, أفلام, مسلسل,
        סרט, 映画, ドラマ, アニメ, 电影, 電影, 영화, 드라마, astérix, eurovision, volksmusik, schlager, chanson, poker, teleshopping
    """

    /** The whole title is just this: a film as likely as a race or a tournament. */
    const val TITLES_OF_THEIR_OWN = "grand prix, gran premio, f1, wimbledon, rally"

    /** What a guide writes when it has no category to give. */
    const val SAYS_NOTHING = """
        undefined, unknown, other, others, none, n a, na, null, general, misc, miscellaneous, various, uncategorized,
        uncategorised, no category, category, tv, program, programme, event, events, special event, special events,
        live, special, sonstiges, andere, autre, autres, divers, otros, otro, altro, inne, outros, övrigt, другое,
        прочее, diğer, غير محدد
    """
}
