package com.paishe.updater.logic

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.URI

class RulesTest {
    private fun start(u: String) = Rules.isAllowedStart(URI(u))
    private fun redirect(u: String) = Rules.isAllowedRedirect(URI(u))

    @Test fun startAddresses() {
        assertEquals(true, start(Feed.FEED_URL))
        assertEquals(true, start("https://github.com:443/atharva26mane/paishe/releases/download/v1.0.0/a.apk"))
        assertEquals(false, start("http://github.com/atharva26mane/paishe/releases/latest/download/latest.json"))
        assertEquals(false, start("https://github.com:444/atharva26mane/paishe/releases/latest"))
        assertEquals(false, start("https://a:b@github.com/atharva26mane/paishe/releases/latest"))
        assertEquals(false, start("https://github.com.evil.com/atharva26mane/paishe/releases/latest"))
        assertEquals(false, start("https://api.github.com/atharva26mane/paishe/releases/latest"))
        assertEquals(false, start("https://github.com/atharva26mane/paishe/issues"))
        assertEquals(false, start("https://github.com/atharva26mane/paishe/releases/../../x/y"))
        assertEquals(false, start("https://github.com/atharva26mane/paishe/releases/%2E%2E/x"))
        // GitHub's storage is only allowed as a redirect target, never as a start.
        assertEquals(false, start("https://release-assets.githubusercontent.com/github-production-release-asset/1/2"))
    }

    @Test fun redirectTargets() {
        assertEquals(true, redirect("https://github.com/atharva26mane/paishe/releases/download/v0.10.0/latest.json"))
        assertEquals(true, redirect("https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sig=x"))
        assertEquals(true, redirect("https://objects.githubusercontent.com/github-production-release-asset-2e65be/1/2"))
        assertEquals(false, redirect("http://objects.githubusercontent.com/x"))
        assertEquals(false, redirect("https://evil.githubusercontent.com/x"))
        assertEquals(false, redirect("https://raw.githubusercontent.com/atharva26mane/paishe/main/x"))
        assertEquals(false, redirect("https://objects.githubusercontent.com.evil.com/x"))
        assertEquals(false, redirect("https://objects.githubusercontent.com:8443/x"))
        assertEquals(false, redirect("https://example.com/"))
        assertEquals(false, redirect("file:///data/x"))
    }
}
