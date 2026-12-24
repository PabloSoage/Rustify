package com.varuna.rustify.platform

import kotlin.test.Test
import kotlin.test.assertEquals

class LogRedactionTest {
    private fun check(expected: String, line: String) = assertEquals(expected, LogRedaction.redact(line))

    @Test
    fun whatIsAnAccountIsGone() {
        check("got sp_dc=…; path=/", "got sp_dc=AQBxyz123-_; path=/")
        check("Cookie: …", "Cookie: SID=abcd1234; SAPISID=efgh/5678")
        check("""{"accessToken":"…","expires":3600}""", """{"accessToken":"BQDabc.def","expires":3600}""")
        check("Authorization: …", "Authorization: Bearer BQDabcdefgh")
        check("sent Bearer …", "sent Bearer BQDabcdefgh")
        check("password=…&x=1", "password=hunter22&x=1")
        check("__Secure-3PAPISID=…", "__Secure-3PAPISID=efgh/5678")
    }

    @Test
    fun anAddressKeepsWhereAndLosesWhat() {
        check("GET https://rr1.googlevideo.com/videoplayback?… 403", "GET https://rr1.googlevideo.com/videoplayback?expire=1&sig=AB 403")
        check("http://…@nas:4533/rest", "http://pablo:clave@nas:4533/rest")
        check("travel:…", "travel:42.88052,-8.54569")
    }

    @Test
    fun theRestIsLeftAsItIs() {
        for (line in listOf(
            "12-24 10:11:12.123  1234  1240 I RustifyCore: resolved track:4uLU6hMCjMI75M1A2tKUQC in 120 ms",
            "session restored, tokens left: 3",
            "at com.varuna.rustify.Foo.bar(Foo.kt:12)",
            "gain -7.25, peak 0.98",
        )) check(line, line)
    }
}
