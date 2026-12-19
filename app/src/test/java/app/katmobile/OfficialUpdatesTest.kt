package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class OfficialUpdatesTest {
    @Test fun comparesNumberComponents(){
        assertTrue(UpdateFeed.newer("1.43.0","1.42.2"))
        assertTrue(UpdateFeed.newer("1.100.0","1.99.9"))
        assertFalse(UpdateFeed.newer("1.43.0","1.43.0-studio"))
        assertFalse(UpdateFeed.newer("1.42.2","1.43.0"))
    }
    @Test fun restrictsApkToOfficialRelease(){
        val file="KAT-Mobile-1.43.0.apk"
        val url=UpdateFeed.repo+"/releases/download/v1.43.0/"+file
        val json="""{"tag_name":"v1.43.0","draft":false,"prerelease":false,"assets":[{"name":"$file","browser_download_url":"$url"}]}"""
        assertEquals(url,UpdateFeed.parse(json).apk)
        assertNull(UpdateFeed.parse(json.replace("github.com","example.org")).apk)
        assertTrue(runCatching{UpdateFeed.parse(json.replace("false","true"))}.isFailure)
    }
}
