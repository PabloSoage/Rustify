package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YtmCookiesTest {
    @Test
    fun aSiteWithItsOwnKeyIsLeftAsItIs() {
        assertEquals("SID=a; SAPISID=b", YtmCookies.whole("SID=a; SAPISID=b", "SAPISID=other"))
        assertEquals("SID=a; __Secure-3PAPISID=b", YtmCookies.whole("SID=a; __Secure-3PAPISID=b", null))
    }

    @Test
    fun theKeyComesFromGoogleWhenTheSiteIsSignedInWithoutIt() {
        assertEquals("LOGIN_INFO=a; __Secure-3PAPISID=k", YtmCookies.whole("LOGIN_INFO=a", "NID=1; __Secure-3PAPISID=k"))
        assertEquals("LOGIN_INFO=a; __Secure-3PAPISID=s", YtmCookies.whole("LOGIN_INFO=a", "SAPISID=s; __Secure-3PAPISID=k"))
    }

    @Test
    fun aVisitorIsNotSignedIn() {
        assertNull(YtmCookies.whole("VISITOR_INFO1_LIVE=x", "SAPISID=s"))
        assertNull(YtmCookies.whole("LOGIN_INFO=a", "NID=1"))
        assertNull(YtmCookies.whole("LOGIN_INFO=a; SAPISID=", null))
    }
}
