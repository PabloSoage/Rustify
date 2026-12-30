// sharedUi/src/commonMain/kotlin/com/varuna/rustify/travel/CountryPlaces.kt
package com.varuna.rustify.travel

/** About the middle of each country, by its ISO code: where a mark for the whole of it goes on a map of the world. */
object CountryPlaces {
    /** Code, latitude and longitude in whole degrees; near the people where the middle is empty land. */
    private const val PLACES =
        "AD 42 1;AE 24 54;AF 34 66;AG 17 -62;AI 18 -63;AL 41 20;AM 40 45;AO -12 17;AQ -80 0;AR -35 -64;AS -14 -170;AT 47 14;AU -27 140;AW 12 -70;AX 60 20;AZ 40 48;" +
            "BA 44 18;BB 13 -59;BD 24 90;BE 51 5;BF 12 -2;BG 43 25;BH 26 51;BI -3 30;BJ 9 2;BL 18 -63;BM 32 -65;BN 4 115;BO -17 -65;BQ 12 -68;BR -12 -50;BS 24 -76;BT 27 90;BW -22 24;BY 53 28;BZ 17 -89;" +
            "CA 52 -100;CC -12 97;CD -3 23;CF 7 21;CG -1 15;CH 47 8;CI 8 -5;CK -21 -160;CL -33 -71;CM 6 12;CN 34 108;CO 4 -73;CR 10 -84;CU 22 -79;CV 15 -24;CW 12 -69;CX -10 106;CY 35 33;CZ 50 15;" +
            "DE 51 10;DJ 11 42;DK 56 10;DM 15 -61;DO 19 -70;DZ 34 3;EC -1 -78;EE 59 26;EG 27 30;EH 25 -13;ER 15 39;ES 40 -4;ET 8 38;FI 63 26;FJ -18 178;FK -52 -59;FM 7 158;FO 62 -7;FR 47 2;" +
            "GA -1 12;GB 54 -2;GD 12 -62;GE 42 43;GF 4 -53;GG 49 -3;GH 8 -1;GI 36 -5;GL 65 -42;GM 13 -16;GN 11 -10;GP 16 -62;GQ 2 10;GR 39 22;GT 15 -90;GU 13 145;GW 12 -15;GY 5 -59;" +
            "HK 22 114;HN 15 -87;HR 45 16;HT 19 -72;HU 47 20;ID -4 114;IE 53 -8;IL 31 35;IM 54 -5;IN 22 79;IO -6 72;IQ 33 44;IR 32 53;IS 65 -18;IT 43 12;JE 49 -2;JM 18 -77;JO 31 36;JP 36 138;" +
            "KE 0 38;KG 41 75;KH 13 105;KI 1 173;KM -12 44;KN 17 -63;KP 40 127;KR 36 128;KW 29 48;KY 19 -81;KZ 48 67;LA 18 105;LB 34 36;LC 14 -61;LI 47 10;LK 7 81;LR 6 -9;LS -29 28;LT 55 24;LU 50 6;LV 57 25;LY 29 17;" +
            "MA 32 -6;MC 44 7;MD 47 29;ME 43 19;MF 18 -63;MG -19 47;MH 7 171;MK 42 22;ML 15 -5;MM 21 96;MN 47 104;MO 22 114;MP 15 146;MQ 15 -61;MR 19 -12;MS 17 -62;MT 36 14;MU -20 58;MV 3 73;MW -13 34;MX 23 -102;MY 4 102;MZ -18 35;" +
            "NA -22 17;NC -21 166;NE 15 8;NF -29 168;NG 9 8;NI 13 -85;NL 52 5;NO 61 9;NP 28 84;NR -1 167;NU -19 -170;NZ -41 174;OM 21 57;PA 9 -80;PE -10 -76;PF -18 -149;PG -6 145;PH 13 122;PK 30 70;PL 52 19;PM 47 -56;PN -25 -130;PR 18 -66;PS 32 35;PT 40 -8;PW 7 134;PY -23 -58;" +
            "QA 25 51;RE -21 56;RO 46 25;RS 44 21;RU 56 45;RW -2 30;SA 24 45;SB -8 159;SC -5 55;SD 16 30;SE 60 15;SG 1 104;SH -16 -6;SI 46 15;SJ 78 16;SK 49 19;SL 8 -12;SM 44 12;SN 14 -14;SO 5 46;SR 4 -56;SS 7 30;ST 0 7;SV 14 -89;SX 18 -63;SY 35 38;SZ -27 31;" +
            "TC 22 -72;TD 15 19;TG 8 1;TH 15 101;TJ 39 71;TK -9 -172;TL -9 126;TM 39 60;TN 35 9;TO -20 -175;TR 39 35;TT 11 -61;TV -8 179;TW 24 121;TZ -6 35;UA 49 32;UG 1 32;US 39 -98;UY -33 -56;UZ 41 64;VA 42 12;VC 13 -61;VE 8 -66;VG 18 -65;VI 18 -65;VN 16 108;VU -16 167;" +
            "WF -13 -176;WS -14 -172;XK 43 21;YE 15 48;YT -13 45;ZA -29 24;ZM -14 28;ZW -19 30"

    private val all: Map<String, TravelRouting.Geo> by lazy {
        PLACES.split(';').associate { one -> one.split(' ').let { (code, lat, lon) -> code to TravelRouting.Geo(lat.toDouble(), lon.toDouble(), code) } }
    }

    /** Null for what is no country: "XW" is the whole world in MusicBrainz. */
    fun of(code: String): TravelRouting.Geo? = all[code.uppercase()]

    val codes: Set<String> get() = all.keys
}
